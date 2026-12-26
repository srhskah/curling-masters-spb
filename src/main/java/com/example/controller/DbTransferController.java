package com.example.controller;

import com.example.entity.DbTransferAudit;
import com.example.entity.User;
import com.example.security.antibot.HighRiskAdminAction;
import com.example.security.antibot.RequireActionPassword;
import com.example.service.DbTransferService;
import com.example.service.DbTransferService.ExportMode;
import com.example.service.DbTransferService.ImportMode;
import com.example.service.UserService;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping({"/ops/console/db", "/admin/console/db"})
@PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('ADMIN')")
public class DbTransferController {

    private final DbTransferService dbTransferService;
    private final UserService userService;

    public DbTransferController(DbTransferService dbTransferService, UserService userService) {
        this.dbTransferService = dbTransferService;
        this.userService = userService;
    }

    private User currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            return userService.findByUsername(auth.getName());
        }
        return null;
    }

    /**
     * 成功时直接下发文件流。使用 InputStreamResource + octet-stream，
     * 避免 StreamingResponseBody + application/sql 触发 No converter 导致导出失败。
     */
    @PostMapping("/export")
    public ResponseEntity<Resource> export(@RequestParam("mode") String mode) {
        User user = currentUser();
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        try {
            ExportMode exportMode = ExportMode.from(mode);
            Map<String, Object> meta = dbTransferService.exportDatabase(exportMode, user);
            String token = String.valueOf(meta.get("tempToken"));
            String filename = String.valueOf(meta.get("filename"));
            Resource fileResource = dbTransferService.resolveExportResource(token);
            Path path = fileResource.getFile().toPath();
            long size = Files.size(path);

            InputStream raw = Files.newInputStream(path);
            InputStream deleting = new FilterInputStream(raw) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // ignore
                        }
                    }
                }
            };
            InputStreamResource body = new InputStreamResource(deleting) {
                @Override
                public String getFilename() {
                    return filename;
                }

                @Override
                public long contentLength() {
                    return size;
                }
            };

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .header("X-Export-Filename", filename)
                    .header("X-Export-Sha256", String.valueOf(meta.get("sha256")))
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(size)
                    .body(body);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (SecurityException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "导出失败：" + e.getMessage(), e);
        }
    }

    @PostMapping("/import")
    @ResponseBody
    @RequireActionPassword(HighRiskAdminAction.DB_IMPORT)
    public Map<String, Object> importDb(@RequestParam("mode") String mode,
                                        @RequestParam("file") MultipartFile file,
                                        @RequestParam("signature") String signature) {
        Map<String, Object> result = new HashMap<>();
        User user = currentUser();
        if (user == null) {
            result.put("success", false);
            result.put("message", "请先登录");
            return result;
        }
        try {
            ImportMode importMode = ImportMode.from(mode);
            return dbTransferService.importDatabase(importMode, file, signature, user);
        } catch (SecurityException e) {
            result.put("success", false);
            result.put("message", e.getMessage());
            return result;
        } catch (IllegalArgumentException e) {
            result.put("success", false);
            result.put("message", e.getMessage());
            return result;
        } catch (Exception e) {
            result.put("success", false);
            result.put("message", "导入失败：" + e.getMessage());
            return result;
        }
    }

    @GetMapping("/audits")
    @ResponseBody
    public List<DbTransferAudit> audits(@RequestParam(defaultValue = "30") int limit) {
        return dbTransferService.listRecentAudits(limit);
    }
}
