package com.example.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.entity.DbTransferAudit;
import com.example.entity.User;
import com.example.mapper.DbTransferAuditMapper;
import com.example.service.DbTransferService;
import com.example.util.SignatureValidation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class DbTransferServiceImpl implements DbTransferService {

    private static final Logger log = LoggerFactory.getLogger(DbTransferServiceImpl.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final Pattern DANGEROUS_DDL = Pattern.compile(
            "^(?i)\\s*(DROP|ALTER|CREATE|RENAME|TRUNCATE)\\b");
    private static final Pattern USE_DB = Pattern.compile("(?i)^\\s*USE\\s+[`'\"]?([\\w$]+)[`'\"]?\\s*;?\\s*$");
    private static final Pattern INSERT_INTO = Pattern.compile("(?i)^(\\s*INSERT\\s+)(INTO\\b)");
    private static final Pattern REPLACE_INTO = Pattern.compile("(?i)^(\\s*)REPLACE(\\s+INTO\\b)");

    /** 业务快照导出时排除：会话与迁移元数据表 */
    private static final java.util.Set<String> SNAPSHOT_EXCLUDED_TABLES = java.util.Set.of(
            "SPRING_SESSION",
            "SPRING_SESSION_ATTRIBUTES",
            "FLYWAY_SCHEMA_HISTORY"
    );

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final DbTransferAuditMapper auditMapper;
    private final ObjectMapper objectMapper;
    /** token → 待下载导出文件（一次性） */
    private final ConcurrentHashMap<String, ExportTemp> exportTemps = new ConcurrentHashMap<>();

    @Value("${app.db-transfer.max-upload-bytes:536870912}")
    private long maxUploadBytes;

    @Value("${app.db-transfer.export-batch-rows:200}")
    private int exportBatchRows;

    public DbTransferServiceImpl(DataSource dataSource,
                                 JdbcTemplate jdbcTemplate,
                                 DbTransferAuditMapper auditMapper,
                                 ObjectMapper objectMapper) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
        this.auditMapper = auditMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public Map<String, Object> exportDatabase(ExportMode mode, User operator) {
        if (operator == null || operator.getRole() == null
                || (operator.getRole() != 0 && operator.getRole() != 1)) {
            throw new SecurityException("仅超级管理员或普通管理员可导出");
        }
        Objects.requireNonNull(mode, "mode");

        Path temp = null;
        String filename = null;
        long size = 0L;
        String sha = null;
        List<String> tables = List.of();
        try {
            String dbName = currentDatabase();
            String ts = LocalDateTime.now().format(TS);
            filename = "curling_masters_" + mode.name().toLowerCase(Locale.ROOT) + "_" + ts + ".sql";
            temp = Files.createTempFile("db-export-", ".sql");
            tables = listBaseTables(dbName, mode.isBusinessSnapshot());

            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(Files.newOutputStream(temp), StandardCharsets.UTF_8))) {
                w.write("-- Curling Masters DB export\n");
                w.write("-- mode=" + mode.name() + " database=" + dbName + " at=" + ts + "\n");
                w.write("-- operator=" + nullToEmpty(operator.getUsername()) + "\n");
                if (mode.isBusinessSnapshot()) {
                    w.write("-- business-snapshot: exclude SPRING_SESSION, SPRING_SESSION_ATTRIBUTES, flyway_schema_history\n");
                }
                w.write("SET NAMES utf8mb4;\n");
                w.write("SET FOREIGN_KEY_CHECKS=0;\n\n");

                for (String table : tables) {
                    if (mode.includesSchema()) {
                        writeSchema(w, table);
                    }
                    if (mode.includesData()) {
                        writeData(w, table);
                    }
                }
                w.write("\nSET FOREIGN_KEY_CHECKS=1;\n");
            }

            size = Files.size(temp);
            sha = sha256OfFile(temp);
            String token = UUID.randomUUID().toString().replace("-", "");
            exportTemps.put(token, new ExportTemp(temp, filename, size));

            saveAudit(operator, "EXPORT", mode.name(), filename, size, sha, null,
                    "SUCCESS", "导出成功：" + mode.getLabel(),
                    Map.of("tableCount", tables.size(), "tempToken", token));

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", true);
            out.put("filename", filename);
            out.put("fileSize", size);
            out.put("sha256", sha);
            out.put("tempToken", token);
            out.put("mode", mode.name());
            out.put("message", "导出成功");
            return out;
        } catch (Exception e) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // ignore
                }
            }
            saveAudit(operator, "EXPORT", mode.name(), filename, size, sha, null,
                    "FAILED", truncate(e.getMessage(), 900), Map.of());
            throw e instanceof RuntimeException re ? re : new IllegalStateException("导出失败：" + e.getMessage(), e);
        }
    }

    @Override
    public Map<String, Object> takeExportFile(String tempToken) {
        if (tempToken == null || tempToken.isBlank()) {
            throw new IllegalArgumentException("缺少导出令牌");
        }
        ExportTemp held = exportTemps.remove(tempToken.trim());
        if (held == null || held.path == null || !Files.isRegularFile(held.path)) {
            if (held != null && held.path != null) {
                try {
                    Files.deleteIfExists(held.path);
                } catch (IOException ignored) {
                    // ignore
                }
            }
            throw new IllegalArgumentException("导出文件不存在或已过期，请重新导出");
        }
        Resource resource = new FileSystemResource(held.path.toFile()) {
            @Override
            public String getFilename() {
                return held.filename;
            }
        };
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resource", resource);
        out.put("filename", held.filename);
        out.put("fileSize", held.size);
        out.put("path", held.path);
        return out;
    }

    @Override
    public Map<String, Object> importDatabase(ImportMode mode, MultipartFile file, String signature, User operator) {
        if (operator == null || operator.getRole() == null
                || (operator.getRole() != 0 && operator.getRole() != 1)) {
            throw new SecurityException("仅超级管理员或普通管理员可导入");
        }
        Objects.requireNonNull(mode, "mode");
        if (mode.requiresSuperAdmin() && operator.getRole() != 0) {
            throw new SecurityException("普通管理员仅允许「不破坏表结构·仅新增」导入");
        }
        String sign = SignatureValidation.requireNonBlank(signature, "导入须电子签名验收");
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请上传 SQL 文件");
        }
        String original = file.getOriginalFilename() == null ? "upload.sql" : file.getOriginalFilename();
        if (!original.toLowerCase(Locale.ROOT).endsWith(".sql")
                && !original.toLowerCase(Locale.ROOT).endsWith(".txt")) {
            throw new IllegalArgumentException("仅支持 .sql / .txt 文件");
        }
        if (file.getSize() > maxUploadBytes) {
            throw new IllegalArgumentException("文件过大，上限 " + (maxUploadBytes / (1024 * 1024)) + " MB");
        }

        Path temp = null;
        String sha = null;
        long size = file.getSize();
        try {
            temp = Files.createTempFile("db-import-", ".sql");
            try (InputStream in = file.getInputStream()) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                try (DigestInputStream din = new DigestInputStream(in, md)) {
                    Files.copy(din, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    sha = HexFormat.of().formatHex(md.digest());
                }
            }
            size = Files.size(temp);

            ImportStats stats = executeImport(mode, temp);

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("statements", stats.statements);
            detail.put("succeeded", stats.succeeded);
            detail.put("failed", stats.failed);
            detail.put("skipped", stats.skipped);
            detail.put("errors", stats.errors.size() > 20 ? stats.errors.subList(0, 20) : stats.errors);

            String msg = "导入完成：" + mode.getLabel()
                    + "，成功 " + stats.succeeded + "，失败 " + stats.failed
                    + "，跳过 " + stats.skipped;
            saveAudit(operator, "IMPORT", mode.name(), original, size, sha, sign,
                    stats.failed > 0 && stats.succeeded == 0 ? "FAILED" : "SUCCESS",
                    msg, detail);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", stats.failed == 0 || stats.succeeded > 0);
            out.put("message", msg);
            out.put("mode", mode.name());
            out.put("filename", original);
            out.put("fileSize", size);
            out.put("sha256", sha);
            out.put("stats", detail);
            return out;
        } catch (Exception e) {
            saveAudit(operator, "IMPORT", mode.name(), original, size, sha, sign,
                    "FAILED", truncate(e.getMessage(), 900), Map.of());
            throw e instanceof RuntimeException re ? re : new IllegalStateException("导入失败：" + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // ignore
                }
            }
        }
    }

    @Override
    public List<DbTransferAudit> listRecentAudits(int limit) {
        int n = Math.max(1, Math.min(limit, 100));
        try {
            return auditMapper.selectList(Wrappers.<DbTransferAudit>lambdaQuery()
                    .orderByDesc(DbTransferAudit::getCreatedAt)
                    .last("LIMIT " + n));
        } catch (Exception e) {
            log.warn("读取 db_transfer_audit 失败（可能尚未迁移）: {}", e.getMessage());
            return List.of();
        }
    }

    private ImportStats executeImport(ImportMode mode, Path sqlFile) throws Exception {
        String currentDb = currentDatabase();
        ImportStats stats = new ImportStats();
        Connection conn = DataSourceUtils.getConnection(dataSource);
        boolean previousAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(true);
            try (Statement boot = conn.createStatement()) {
                boot.execute("SET FOREIGN_KEY_CHECKS=0");
                boot.execute("SET NAMES utf8mb4");
            }

            try (BufferedReader reader = Files.newBufferedReader(sqlFile, StandardCharsets.UTF_8)) {
                StringBuilder stmtBuf = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("--") || trimmed.startsWith("#")) {
                        continue;
                    }
                    if (trimmed.startsWith("/*")) {
                        if (!trimmed.contains("*/")) {
                            String more;
                            while ((more = reader.readLine()) != null) {
                                if (more.contains("*/")) {
                                    break;
                                }
                            }
                        }
                        continue;
                    }
                    stmtBuf.append(line).append('\n');
                    if (!trimmed.endsWith(";")) {
                        continue;
                    }
                    String sql = stmtBuf.toString().trim();
                    stmtBuf.setLength(0);
                    if (sql.isEmpty() || ";".equals(sql)) {
                        continue;
                    }
                    if (sql.endsWith(";")) {
                        sql = sql.substring(0, sql.length() - 1).trim();
                    }
                    processOneStatement(conn, mode, currentDb, sql, stats);
                }
                if (stmtBuf.length() > 0) {
                    String sql = stmtBuf.toString().trim();
                    if (!sql.isEmpty()) {
                        processOneStatement(conn, mode, currentDb, sql, stats);
                    }
                }
            }

            try (Statement boot = conn.createStatement()) {
                boot.execute("SET FOREIGN_KEY_CHECKS=1");
            }
        } finally {
            try {
                conn.setAutoCommit(previousAuto);
            } catch (Exception ignored) {
                // ignore
            }
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
        return stats;
    }

    private void processOneStatement(Connection conn, ImportMode mode, String currentDb,
                                     String sql, ImportStats stats) {
        stats.statements++;
        String transformed;
        try {
            transformed = transformStatement(mode, currentDb, sql);
        } catch (IllegalArgumentException ex) {
            stats.skipped++;
            stats.errors.add(truncate(ex.getMessage(), 200));
            return;
        }
        if (transformed == null || transformed.isBlank()) {
            stats.skipped++;
            return;
        }
        try (Statement st = conn.createStatement()) {
            st.execute(transformed);
            stats.succeeded++;
        } catch (Exception e) {
            stats.failed++;
            stats.errors.add(truncate(e.getMessage(), 200));
            log.warn("导入语句失败: {}", truncate(e.getMessage(), 300));
        }
    }

    private String transformStatement(ImportMode mode, String currentDb, String sql) {
        String head = sql.trim();
        Matcher use = USE_DB.matcher(head);
        if (use.matches()) {
            String target = use.group(1);
            if (!currentDb.equalsIgnoreCase(target)) {
                throw new IllegalArgumentException("禁止切换到其他库: " + target);
            }
            return null;
        }
        if (head.regionMatches(true, 0, "SET ", 0, 4)) {
            return sql;
        }

        if (mode == ImportMode.FULL_REPLACE) {
            return sql;
        }

        if (DANGEROUS_DDL.matcher(head).find()) {
            if (mode == ImportMode.DATA_OVERWRITE && head.regionMatches(true, 0, "TRUNCATE", 0, 8)) {
                return sql;
            }
            throw new IllegalArgumentException("当前模式禁止结构类语句: " + truncate(head, 80));
        }

        if (mode == ImportMode.DATA_INSERT_ONLY) {
            if (head.regionMatches(true, 0, "DELETE", 0, 6)
                    || head.regionMatches(true, 0, "UPDATE", 0, 6)
                    || head.regionMatches(true, 0, "TRUNCATE", 0, 8)) {
                throw new IllegalArgumentException("仅新增模式禁止删除/更新/清空: " + truncate(head, 80));
            }
            String upper = head.toUpperCase(Locale.ROOT);
            if (upper.startsWith("INSERT") && upper.contains(" IGNORE ")) {
                return sql;
            }
            Matcher rep = REPLACE_INTO.matcher(sql);
            if (rep.find()) {
                return rep.replaceFirst("$1INSERT IGNORE$2");
            }
            Matcher ins = INSERT_INTO.matcher(sql);
            if (ins.find()) {
                return ins.replaceFirst("$1IGNORE $2");
            }
            if (head.regionMatches(true, 0, "INSERT", 0, 6)) {
                return sql;
            }
            throw new IllegalArgumentException("仅新增模式仅允许 INSERT: " + truncate(head, 80));
        }

        if (head.regionMatches(true, 0, "DELETE", 0, 6)
                || head.regionMatches(true, 0, "UPDATE", 0, 6)
                || head.regionMatches(true, 0, "TRUNCATE", 0, 8)) {
            return sql;
        }
        Matcher ins = INSERT_INTO.matcher(sql);
        if (ins.find()) {
            return ins.replaceFirst("REPLACE $2");
        }
        if (head.regionMatches(true, 0, "REPLACE", 0, 7)) {
            return sql;
        }
        throw new IllegalArgumentException("覆盖导入模式不支持的语句: " + truncate(head, 80));
    }

    private void writeSchema(BufferedWriter w, String table) throws Exception {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SHOW CREATE TABLE `" + escapeIdent(table) + "`");
        if (rows.isEmpty()) {
            return;
        }
        Object create = rows.get(0).get("Create Table");
        if (create == null) {
            create = rows.get(0).values().stream().skip(1).findFirst().orElse(null);
        }
        if (create == null) {
            return;
        }
        w.write("DROP TABLE IF EXISTS `" + escapeIdent(table) + "`;\n");
        w.write(String.valueOf(create));
        if (!String.valueOf(create).trim().endsWith(";")) {
            w.write(";");
        }
        w.write("\n\n");
    }

    private void writeData(BufferedWriter w, String table) throws Exception {
        String safeTable = escapeIdent(table);
        Connection conn = DataSourceUtils.getConnection(dataSource);
        try (Statement st = conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            st.setFetchSize(Integer.MIN_VALUE);
            try (ResultSet rs = st.executeQuery("SELECT * FROM `" + safeTable + "`")) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                if (colCount == 0) {
                    return;
                }
                StringBuilder colList = new StringBuilder();
                for (int i = 1; i <= colCount; i++) {
                    if (i > 1) colList.append(", ");
                    colList.append('`').append(escapeIdent(meta.getColumnLabel(i))).append('`');
                }
                List<String> valueRows = new ArrayList<>();
                while (rs.next()) {
                    StringBuilder vals = new StringBuilder("(");
                    for (int i = 1; i <= colCount; i++) {
                        if (i > 1) vals.append(", ");
                        vals.append(sqlLiteral(rs, i, meta.getColumnType(i)));
                    }
                    vals.append(')');
                    valueRows.add(vals.toString());
                    if (valueRows.size() >= Math.max(1, exportBatchRows)) {
                        flushInsertBatch(w, safeTable, colList.toString(), valueRows);
                        valueRows.clear();
                    }
                }
                if (!valueRows.isEmpty()) {
                    flushInsertBatch(w, safeTable, colList.toString(), valueRows);
                }
            }
        } finally {
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
        w.write("\n");
    }

    private void flushInsertBatch(BufferedWriter w, String table, String cols, List<String> valueRows) throws IOException {
        w.write("INSERT INTO `");
        w.write(table);
        w.write("` (");
        w.write(cols);
        w.write(") VALUES\n");
        for (int i = 0; i < valueRows.size(); i++) {
            if (i > 0) w.write(",\n");
            w.write(valueRows.get(i));
        }
        w.write(";\n");
    }

    private String sqlLiteral(ResultSet rs, int index, int jdbcType) throws Exception {
        Object v = rs.getObject(index);
        if (v == null || rs.wasNull()) {
            return "NULL";
        }
        switch (jdbcType) {
            case Types.BOOLEAN:
            case Types.BIT:
            case Types.TINYINT:
            case Types.SMALLINT:
            case Types.INTEGER:
            case Types.BIGINT:
            case Types.FLOAT:
            case Types.REAL:
            case Types.DOUBLE:
            case Types.DECIMAL:
            case Types.NUMERIC:
                return String.valueOf(v);
            case Types.BINARY:
            case Types.VARBINARY:
            case Types.LONGVARBINARY:
            case Types.BLOB: {
                byte[] bytes = rs.getBytes(index);
                if (bytes == null) return "NULL";
                return "0x" + HexFormat.of().formatHex(bytes);
            }
            default: {
                String s = rs.getString(index);
                if (s == null) return "NULL";
                return "'" + escapeSqlString(s) + "'";
            }
        }
    }

    private static String escapeSqlString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\0' -> sb.append("\\0");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\b' -> sb.append("\\b");
                case '\t' -> sb.append("\\t");
                case '\u001A' -> sb.append("\\Z");
                case '"' -> sb.append("\\\"");
                case '\'' -> sb.append("\\'");
                case '\\' -> sb.append("\\\\");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private List<String> listBaseTables(String dbName, boolean businessSnapshot) throws Exception {
        List<String> tables = new ArrayList<>();
        Connection conn = DataSourceUtils.getConnection(dataSource);
        try {
            DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getTables(dbName, null, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    if (businessSnapshot && SNAPSHOT_EXCLUDED_TABLES.contains(name.toUpperCase(Locale.ROOT))) {
                        continue;
                    }
                    tables.add(name);
                }
            }
        } finally {
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
        tables.sort(String::compareToIgnoreCase);
        return tables;
    }

    private String currentDatabase() {
        String name = jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
        if (name == null || name.isBlank()) {
            throw new IllegalStateException("无法解析当前数据库名");
        }
        return name;
    }

    private void saveAudit(User operator, String direction, String mode, String filename,
                           Long size, String sha, String signature,
                           String status, String message, Map<String, Object> detail) {
        try {
            DbTransferAudit a = new DbTransferAudit();
            a.setOperatorUserId(operator == null ? null : operator.getId());
            a.setOperatorUsername(operator == null ? null : operator.getUsername());
            a.setOperatorRole(operator == null ? null : operator.getRole());
            a.setDirection(direction);
            a.setModeCode(mode);
            a.setFilename(filename);
            a.setFileSize(size);
            a.setFileSha256(sha);
            a.setSignature(signature);
            a.setStatus(status);
            a.setMessage(truncate(message, 1000));
            if (detail != null && !detail.isEmpty()) {
                a.setDetailJson(objectMapper.writeValueAsString(detail));
            }
            a.setCreatedAt(LocalDateTime.now());
            auditMapper.insert(a);
        } catch (Exception e) {
            log.error("写入 db_transfer_audit 失败: {}", e.getMessage());
        }
    }

    private static String sha256OfFile(Path path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(path); DigestInputStream din = new DigestInputStream(in, md)) {
            byte[] buf = new byte[8192];
            while (din.read(buf) >= 0) {
                // drain
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static String escapeIdent(String ident) {
        return ident == null ? "" : ident.replace("`", "``");
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static final class ImportStats {
        int statements;
        int succeeded;
        int failed;
        int skipped;
        final List<String> errors = new ArrayList<>();
    }

    private static final class ExportTemp {
        final Path path;
        final String filename;
        final long size;

        ExportTemp(Path path, String filename, long size) {
            this.path = path;
            this.filename = filename;
            this.size = size;
        }
    }
}
