package com.example.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.entity.Series;
import com.example.entity.Tournament;
import com.example.entity.User;
import com.example.entity.UserRegistrationBan;
import com.example.entity.UserRegistrationBanAcceptance;
import com.example.mapper.UserRegistrationBanAcceptanceMapper;
import com.example.mapper.UserRegistrationBanMapper;
import com.example.service.INotificationService;
import com.example.service.SeasonService;
import com.example.service.SeriesService;
import com.example.service.TournamentService;
import com.example.service.UserRegistrationBanService;
import com.example.service.UserService;
import com.example.util.SignatureValidation;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class UserRegistrationBanServiceImpl implements UserRegistrationBanService {

    private final UserRegistrationBanMapper banMapper;
    private final UserRegistrationBanAcceptanceMapper acceptanceMapper;
    private final UserService userService;
    private final TournamentService tournamentService;
    private final SeriesService seriesService;
    private final SeasonService seasonService;
    private final INotificationService notificationService;
    private final JdbcTemplate jdbcTemplate;

    private volatile Boolean cosignSchemaReady;

    public UserRegistrationBanServiceImpl(UserRegistrationBanMapper banMapper,
                                          UserRegistrationBanAcceptanceMapper acceptanceMapper,
                                          UserService userService,
                                          TournamentService tournamentService,
                                          SeriesService seriesService,
                                          SeasonService seasonService,
                                          INotificationService notificationService,
                                          JdbcTemplate jdbcTemplate) {
        this.banMapper = banMapper;
        this.acceptanceMapper = acceptanceMapper;
        this.userService = userService;
        this.tournamentService = tournamentService;
        this.seriesService = seriesService;
        this.seasonService = seasonService;
        this.notificationService = notificationService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserRegistrationBan createBan(Long userId, String banType, String targetLevelCode,
                                         Long targetSeasonId, Integer targetYear, Integer banCount,
                                         Boolean banFinalTournament, String reason, Long adminUserId,
                                         String signature) {
        return createBans(List.of(userId), banType, targetLevelCode, targetSeasonId, targetYear,
                banCount, banFinalTournament, reason, adminUserId, signature).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("创建禁止报名失败"));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<UserRegistrationBan> createBans(List<Long> userIds, String banType, String targetLevelCode,
                                                   Long targetSeasonId, Integer targetYear, Integer banCount,
                                                   Boolean banFinalTournament, String reason, Long adminUserId,
                                                   String signature) {
        if (userIds == null || userIds.isEmpty()) {
            throw new IllegalArgumentException("用户列表不能为空");
        }
        if (reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("禁止理由不能为空");
        }

        User admin = userService.getById(adminUserId);
        if (admin == null) {
            throw new IllegalArgumentException("管理员不存在");
        }
        Integer adminRole = admin.getRole();
        boolean isSuperAdmin = adminRole != null && adminRole == 0;
        boolean isRoleAdmin = adminRole != null && adminRole == 1;
        if (!isSuperAdmin && !isRoleAdmin) {
            throw new SecurityException("仅超级管理员或普通管理员可禁止报名");
        }

        boolean schemaReady = isCosignSchemaReady();
        String normalizedSig = null;
        if (isRoleAdmin) {
            if (!schemaReady) {
                throw new IllegalStateException("数据库尚未升级会签字段，普通管理员无法发起禁止报名，请由超级管理员操作或先完成迁移");
            }
            normalizedSig = SignatureValidation.requireNonBlank(signature,
                    "普通管理员禁止报名须电子签名，且需超管与至少3名普通管理员会签后生效");
        }

        List<UserRegistrationBan> bans = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        Long currentSeasonId = getCurrentSeasonId();
        Integer currentYear = getCurrentYear();
        LocalDateTime now = LocalDateTime.now();

        for (Long userId : userIds) {
            User user = userService.getById(userId);
            if (user == null) {
                skipped.add("用户不存在:" + userId);
                continue;
            }
            if (!isSuperAdmin) {
                if (user.getRole() == null || user.getRole() != 2) {
                    skipped.add(user.getUsername() + "(仅可禁止普通用户)");
                    continue;
                }
            }

            UserRegistrationBan ban = new UserRegistrationBan();
            ban.setUserId(userId);
            ban.setBanType(banType);
            ban.setTargetLevelCode(targetLevelCode);

            if ("SEASON_ALL".equals(banType) || "SEASON_ALL_BY_LEVEL".equals(banType)) {
                ban.setTargetSeasonId(currentSeasonId);
            }
            if ("YEAR_ALL".equals(banType)) {
                ban.setTargetYear(currentYear);
            }
            if (targetSeasonId != null) {
                ban.setTargetSeasonId(targetSeasonId);
            }
            if (targetYear != null) {
                ban.setTargetYear(targetYear);
            }

            ban.setBanCount(banCount);
            ban.setBanFinalTournament(banFinalTournament != null && banFinalTournament);
            ban.setReason(reason.trim());
            ban.setCreatedBy(adminUserId);
            ban.setCreatedAt(now);

            if (schemaReady) {
                if (isSuperAdmin) {
                    ban.setEffective(true);
                    ban.setEffectiveAt(now);
                    ban.setRequiresCosign(false);
                } else {
                    ban.setEffective(false);
                    ban.setEffectiveAt(null);
                    ban.setRequiresCosign(true);
                }
            }

            banMapper.insert(ban);

            // 双保险：列曾 DEFAULT 1 时，若 ORM 未写出 false，会误成已生效
            if (schemaReady && !isSuperAdmin) {
                ban.setEffective(false);
                ban.setEffectiveAt(null);
                ban.setRequiresCosign(true);
                banMapper.update(null, Wrappers.<UserRegistrationBan>lambdaUpdate()
                        .eq(UserRegistrationBan::getId, ban.getId())
                        .set(UserRegistrationBan::getEffective, false)
                        .set(UserRegistrationBan::getEffectiveAt, null)
                        .set(UserRegistrationBan::getRequiresCosign, true));
            }

            bans.add(ban);

            if (schemaReady && isRoleAdmin && normalizedSig != null) {
                insertOrUpdateAcceptance(ban.getId(), admin, normalizedSig, now);
                // 重新读库再判定，避免内存态与 DB 不一致
                UserRegistrationBan latest = banMapper.selectById(ban.getId());
                if (latest != null) {
                    tryActivateBan(latest, now);
                    ban.setEffective(latest.getEffective());
                    ban.setEffectiveAt(latest.getEffectiveAt());
                    ban.setRequiresCosign(latest.getRequiresCosign());
                }
            }
        }

        if (bans.isEmpty()) {
            String detail = skipped.isEmpty() ? "无有效用户" : String.join("；", skipped);
            throw new IllegalArgumentException("未创建任何禁止记录：" + detail);
        }

        List<UserRegistrationBan> effectiveNow = bans.stream()
                .filter(this::isRecordEffective)
                .collect(Collectors.toList());
        List<UserRegistrationBan> pending = bans.stream()
                .filter(b -> !isRecordEffective(b))
                .collect(Collectors.toList());

        if (!effectiveNow.isEmpty()) {
            sendBanNotification(effectiveNow, admin, false);
        }
        if (!pending.isEmpty()) {
            sendBanNotification(pending, admin, true);
        }

        enrichBans(bans);
        return bans;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> signBan(Long banId, String signature, Long adminUserId) {
        if (banId == null) {
            throw new IllegalArgumentException("禁止记录ID不能为空");
        }
        if (!isCosignSchemaReady()) {
            throw new IllegalStateException("数据库尚未升级会签功能");
        }

        User admin = userService.getById(adminUserId);
        if (admin == null) {
            throw new IllegalArgumentException("管理员不存在");
        }
        Integer role = admin.getRole();
        if (role == null || (role != 0 && role != 1)) {
            throw new SecurityException("仅超级管理员或普通管理员可会签");
        }

        UserRegistrationBan ban = banMapper.selectById(banId);
        if (ban == null) {
            throw new IllegalArgumentException("禁止记录不存在");
        }
        if (isRecordEffective(ban) && !Boolean.TRUE.equals(ban.getRequiresCosign())) {
            throw new IllegalStateException("该禁止报名已生效，无需会签");
        }
        if (isRecordEffective(ban)) {
            Map<String, Object> already = buildSignResult(ban, true);
            already.put("message", "该禁止报名已生效");
            return already;
        }
        if (!Boolean.TRUE.equals(ban.getRequiresCosign())) {
            throw new IllegalStateException("该禁止报名无需会签");
        }

        String sign = SignatureValidation.requireNonBlank(signature);
        LocalDateTime now = LocalDateTime.now();
        insertOrUpdateAcceptance(banId, admin, sign, now);

        boolean wasEffective = isRecordEffective(ban);
        tryActivateBan(ban, now);
        ban = banMapper.selectById(banId);
        enrichBans(List.of(ban));

        boolean nowEffective = isRecordEffective(ban);
        if (!wasEffective && nowEffective) {
            sendBanNotification(List.of(ban), admin, false);
        }

        Map<String, Object> out = buildSignResult(ban, nowEffective);
        out.put("message", nowEffective
                ? "会签已齐，禁止报名已生效"
                : ("已签字，当前进度：" + ban.getCosignProgress()));
        return out;
    }

    @Override
    public boolean isUserBannedForTournament(Long userId, Long tournamentId) {
        if (userId == null || tournamentId == null) {
            return false;
        }

        List<UserRegistrationBan> bans = banMapper.selectList(Wrappers.<UserRegistrationBan>lambdaQuery()
                .eq(UserRegistrationBan::getUserId, userId));
        if (bans.isEmpty()) {
            return false;
        }

        Tournament tournament = tournamentService.getById(tournamentId);
        if (tournament == null) {
            return false;
        }

        for (UserRegistrationBan ban : bans) {
            if (isBanActive(ban, tournamentId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<UserRegistrationBan> getUserBans(Long userId) {
        if (userId == null) {
            return List.of();
        }
        List<UserRegistrationBan> bans = banMapper.selectList(Wrappers.<UserRegistrationBan>lambdaQuery()
                .eq(UserRegistrationBan::getUserId, userId)
                .orderByDesc(UserRegistrationBan::getCreatedAt));
        enrichBans(bans);
        return bans;
    }

    @Override
    public List<UserRegistrationBan> getAllBans() {
        List<UserRegistrationBan> bans = banMapper.selectList(Wrappers.<UserRegistrationBan>lambdaQuery()
                .orderByDesc(UserRegistrationBan::getCreatedAt));
        enrichBans(bans);
        return bans;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeBan(Long banId, Long adminUserId) {
        if (banId == null) {
            throw new IllegalArgumentException("禁止记录ID不能为空");
        }
        UserRegistrationBan ban = banMapper.selectById(banId);
        if (ban == null) {
            throw new IllegalArgumentException("禁止记录不存在");
        }
        banMapper.deleteById(banId);
    }

    @Override
    public boolean isBanActive(UserRegistrationBan ban, Long tournamentId) {
        if (ban == null || tournamentId == null) {
            return false;
        }
        // 未生效（待会签）不拦截报名；缺列/旧数据 effective=null 视为已生效（祖父条款）
        if (!isRecordEffective(ban)) {
            return false;
        }

        Tournament tournament = tournamentService.getById(tournamentId);
        if (tournament == null) {
            return false;
        }

        Series series = tournament.getSeriesId() != null ? seriesService.getById(tournament.getSeriesId()) : null;
        if (series == null) {
            return false;
        }

        com.example.entity.Season season = series.getSeasonId() != null ? seasonService.getById(series.getSeasonId()) : null;
        if (season == null) {
            return false;
        }

        switch (ban.getBanType()) {
            case "FUTURE_TOURNAMENTS_BY_LEVEL":
                if (ban.getTargetLevelCode() != null && ban.getTargetLevelCode().equals(tournament.getLevelCode())) {
                    return isWithinTournamentCount(ban, tournament, series, season);
                }
                break;
            case "FUTURE_SERIES_ALL":
                return isWithinSeriesCount(ban, series, season);
            case "SEASON_ALL_BY_LEVEL":
                if (ban.getTargetSeasonId() != null && ban.getTargetSeasonId().equals(season.getId())
                        && ban.getTargetLevelCode() != null && ban.getTargetLevelCode().equals(tournament.getLevelCode())) {
                    return true;
                }
                break;
            case "SEASON_ALL":
                if (ban.getTargetSeasonId() != null && ban.getTargetSeasonId().equals(season.getId())) {
                    return true;
                }
                break;
            case "YEAR_ALL":
                if (ban.getTargetYear() != null && ban.getTargetYear().equals(season.getYear())) {
                    return true;
                }
                break;
            default:
                break;
        }
        return false;
    }

    /**
     * 记录是否已生效：effective==true，或字段缺失(null)时按已生效（历史数据/未迁移）。
     */
    private boolean isRecordEffective(UserRegistrationBan ban) {
        if (ban == null) {
            return false;
        }
        if (ban.getEffective() == null) {
            return true;
        }
        return Boolean.TRUE.equals(ban.getEffective());
    }

    private void insertOrUpdateAcceptance(Long banId, User admin, String signature, LocalDateTime now) {
        UserRegistrationBanAcceptance existing = acceptanceMapper.selectOne(
                Wrappers.<UserRegistrationBanAcceptance>lambdaQuery()
                        .eq(UserRegistrationBanAcceptance::getBanId, banId)
                        .eq(UserRegistrationBanAcceptance::getUserId, admin.getId())
                        .last("LIMIT 1"));
        if (existing == null) {
            UserRegistrationBanAcceptance acceptance = new UserRegistrationBanAcceptance();
            acceptance.setBanId(banId);
            acceptance.setUserId(admin.getId());
            acceptance.setSignature(signature);
            acceptance.setAcceptedAt(now);
            acceptanceMapper.insert(acceptance);
        } else {
            existing.setSignature(signature);
            existing.setAcceptedAt(now);
            acceptanceMapper.updateById(existing);
        }
    }

    private void tryActivateBan(UserRegistrationBan ban, LocalDateTime now) {
        if (ban == null || ban.getId() == null) {
            return;
        }
        if (Boolean.TRUE.equals(ban.getEffective())) {
            return;
        }
        CosignCounts counts = countAcceptances(ban.getId());
        if (counts.superAdminCount >= REQUIRED_SUPER_ADMIN_SIGNS
                && counts.roleAdminCount >= REQUIRED_ROLE_ADMIN_SIGNS) {
            ban.setEffective(true);
            ban.setEffectiveAt(now);
            ban.setUpdatedAt(now);
            banMapper.update(null, Wrappers.<UserRegistrationBan>lambdaUpdate()
                    .eq(UserRegistrationBan::getId, ban.getId())
                    .set(UserRegistrationBan::getEffective, true)
                    .set(UserRegistrationBan::getEffectiveAt, now)
                    .set(UserRegistrationBan::getUpdatedAt, now));
        }
    }

    private CosignCounts countAcceptances(Long banId) {
        List<UserRegistrationBanAcceptance> accepts = acceptanceMapper.selectList(
                Wrappers.<UserRegistrationBanAcceptance>lambdaQuery()
                        .eq(UserRegistrationBanAcceptance::getBanId, banId));
        Set<Long> signerIds = accepts.stream()
                .map(UserRegistrationBanAcceptance::getUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        int superAdminCount = 0;
        int roleAdminCount = 0;
        if (!signerIds.isEmpty()) {
            Map<Long, User> byId = userService.listByIds(signerIds).stream()
                    .filter(Objects::nonNull)
                    .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
            for (Long sid : signerIds) {
                User su = byId.get(sid);
                Integer role = su == null ? null : su.getRole();
                if (role != null && role == 0) {
                    superAdminCount++;
                } else if (role != null && role == 1) {
                    roleAdminCount++;
                }
            }
        }
        return new CosignCounts(superAdminCount, roleAdminCount, accepts);
    }

    private Map<String, Object> buildSignResult(UserRegistrationBan ban, boolean effective) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("banId", ban.getId() == null ? null : String.valueOf(ban.getId()));
        out.put("effective", effective);
        CosignCounts counts = countAcceptances(ban.getId());
        out.put("superAdminSigned", counts.superAdminCount);
        out.put("roleAdminSigned", counts.roleAdminCount);
        out.put("requiredSuperAdmin", REQUIRED_SUPER_ADMIN_SIGNS);
        out.put("requiredRoleAdmin", REQUIRED_ROLE_ADMIN_SIGNS);
        out.put("cosignProgress", formatProgress(counts.superAdminCount, counts.roleAdminCount));
        return out;
    }

    private void enrichBans(List<UserRegistrationBan> bans) {
        if (bans == null || bans.isEmpty()) {
            return;
        }

        Set<Long> userIds = bans.stream().map(UserRegistrationBan::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> adminIds = bans.stream().map(UserRegistrationBan::getCreatedBy).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = new HashMap<>();
        if (!userIds.isEmpty() || !adminIds.isEmpty()) {
            Set<Long> all = new java.util.HashSet<>(userIds);
            all.addAll(adminIds);
            names = userService.listByIds(all).stream()
                    .filter(Objects::nonNull)
                    .collect(Collectors.toMap(User::getId, User::getUsername, (a, b) -> a));
        }
        for (UserRegistrationBan ban : bans) {
            ban.setUsername(names.get(ban.getUserId()));
            ban.setCreatedByUsername(names.get(ban.getCreatedBy()));
            if (ban.getEffective() == null) {
                // 展示层：缺列按已生效
                ban.setEffective(true);
            }
        }

        if (!isCosignSchemaReady()) {
            for (UserRegistrationBan ban : bans) {
                ban.setCosignProgress(null);
                ban.setAcceptances(List.of());
            }
            return;
        }

        List<Long> banIds = bans.stream().map(UserRegistrationBan::getId).filter(Objects::nonNull).collect(Collectors.toList());
        if (banIds.isEmpty()) {
            return;
        }
        List<UserRegistrationBanAcceptance> allAccepts;
        try {
            allAccepts = acceptanceMapper.selectList(
                    Wrappers.<UserRegistrationBanAcceptance>lambdaQuery()
                            .in(UserRegistrationBanAcceptance::getBanId, banIds)
                            .orderByAsc(UserRegistrationBanAcceptance::getAcceptedAt));
        } catch (DataAccessException ex) {
            cosignSchemaReady = false;
            return;
        }

        Set<Long> signerIds = allAccepts.stream()
                .map(UserRegistrationBanAcceptance::getUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, User> signerById = signerIds.isEmpty() ? Map.of() : userService.listByIds(signerIds).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
        for (UserRegistrationBanAcceptance a : allAccepts) {
            User su = signerById.get(a.getUserId());
            if (su != null) {
                a.setUsername(su.getUsername());
                a.setRole(su.getRole());
            }
        }
        Map<Long, List<UserRegistrationBanAcceptance>> byBan = allAccepts.stream()
                .collect(Collectors.groupingBy(UserRegistrationBanAcceptance::getBanId));

        for (UserRegistrationBan ban : bans) {
            List<UserRegistrationBanAcceptance> list = byBan.getOrDefault(ban.getId(), List.of());
            ban.setAcceptances(list);
            if (Boolean.TRUE.equals(ban.getRequiresCosign()) && !Boolean.TRUE.equals(ban.getEffective())) {
                int sa = 0;
                int ra = 0;
                for (UserRegistrationBanAcceptance a : list) {
                    if (a.getRole() != null && a.getRole() == 0) sa++;
                    else if (a.getRole() != null && a.getRole() == 1) ra++;
                }
                ban.setCosignProgress(formatProgress(sa, ra));
            } else if (Boolean.TRUE.equals(ban.getRequiresCosign())) {
                ban.setCosignProgress("已生效");
            } else {
                ban.setCosignProgress(null);
            }
        }
    }

    private static String formatProgress(int superAdminCount, int roleAdminCount) {
        return "超管 " + superAdminCount + "/" + REQUIRED_SUPER_ADMIN_SIGNS
                + "，普管 " + roleAdminCount + "/" + REQUIRED_ROLE_ADMIN_SIGNS;
    }

    private boolean isCosignSchemaReady() {
        Boolean cached = cosignSchemaReady;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (cosignSchemaReady != null) {
                return cosignSchemaReady;
            }
            try {
                Integer n = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.COLUMNS "
                                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_registration_ban' "
                                + "AND COLUMN_NAME = 'effective'",
                        Integer.class);
                boolean ready = n != null && n > 0;
                if (ready) {
                    Integer t = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM information_schema.TABLES "
                                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_registration_ban_acceptance'",
                            Integer.class);
                    ready = t != null && t > 0;
                }
                cosignSchemaReady = ready;
            } catch (Exception e) {
                cosignSchemaReady = false;
            }
            return cosignSchemaReady;
        }
    }

    private boolean isWithinTournamentCount(UserRegistrationBan ban, Tournament tournament, Series series, com.example.entity.Season season) {
        if (ban.getBanCount() == null || ban.getBanCount() <= 0) {
            return false;
        }
        LocalDateTime banTime = ban.getCreatedAt();
        List<Tournament> sameLevelTournaments = tournamentService.lambdaQuery()
                .eq(Tournament::getLevelCode, ban.getTargetLevelCode())
                .ge(Tournament::getCreatedAt, banTime)
                .orderByAsc(Tournament::getCreatedAt)
                .list();
        int tournamentIndex = 0;
        for (int i = 0; i < sameLevelTournaments.size(); i++) {
            if (sameLevelTournaments.get(i).getId().equals(tournament.getId())) {
                tournamentIndex = i + 1;
                break;
            }
        }
        return tournamentIndex <= ban.getBanCount();
    }

    private boolean isWithinSeriesCount(UserRegistrationBan ban, Series series, com.example.entity.Season season) {
        if (ban.getBanCount() == null || ban.getBanCount() <= 0) {
            return false;
        }
        LocalDateTime banTime = ban.getCreatedAt();
        List<Series> seriesList = seriesService.lambdaQuery()
                .ge(Series::getCreatedAt, banTime)
                .orderByAsc(Series::getCreatedAt)
                .list();
        int seriesIndex = 0;
        for (int i = 0; i < seriesList.size(); i++) {
            if (seriesList.get(i).getId().equals(series.getId())) {
                seriesIndex = i + 1;
                break;
            }
        }
        return seriesIndex <= ban.getBanCount();
    }

    private void sendBanNotification(List<UserRegistrationBan> bans, User admin, boolean pending) {
        if (bans.isEmpty()) {
            return;
        }
        StringBuilder content = new StringBuilder();
        if (pending) {
            content.append("管理员 **").append(admin.getUsername())
                    .append("** 发起了禁止报名（待会签，需 1 名超级管理员 + 至少 3 名普通管理员签字后生效）：\n\n");
        } else {
            content.append("管理员 **").append(admin.getUsername()).append("** 对以下用户执行了禁止报名操作：\n\n");
        }
        for (UserRegistrationBan ban : bans) {
            User user = userService.getById(ban.getUserId());
            if (user != null) {
                content.append("- **").append(user.getUsername()).append("**：")
                        .append(getBanTypeDescription(ban))
                        .append("\n  理由：").append(ban.getReason()).append("\n\n");
            }
        }
        content.append("发布时间：").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        notificationService.sendSystemNotification(
                pending ? "禁止报名待会签" : "用户禁止报名通报",
                content.toString(),
                "USER_REGISTRATION_BAN",
                null
        );
    }

    private String getBanTypeDescription(UserRegistrationBan ban) {
        String baseDesc = "";
        switch (ban.getBanType()) {
            case "FUTURE_TOURNAMENTS_BY_LEVEL":
                baseDesc = "禁止报名往后" + ban.getBanCount() + "届" + ban.getTargetLevelCode() + "赛事";
                break;
            case "FUTURE_SERIES_ALL":
                baseDesc = "禁止报名往后" + ban.getBanCount() + "个系列所有赛事";
                break;
            case "SEASON_ALL_BY_LEVEL":
                baseDesc = "禁止报名本赛季所有" + ban.getTargetLevelCode() + "赛事";
                break;
            case "SEASON_ALL":
                baseDesc = "禁止报名本赛季所有赛事";
                break;
            case "YEAR_ALL":
                baseDesc = "禁止报名本年度所有赛事";
                break;
            default:
                baseDesc = ban.getBanType() == null ? "" : ban.getBanType();
                break;
        }
        if (Boolean.TRUE.equals(ban.getBanFinalTournament())) {
            baseDesc += "，并不准被选入赛季总决赛/年终总决赛";
        }
        return baseDesc;
    }

    private Long getCurrentSeasonId() {
        List<com.example.entity.Season> seasons = seasonService.lambdaQuery()
                .orderByDesc(com.example.entity.Season::getCreatedAt)
                .list();
        return seasons.isEmpty() ? null : seasons.get(0).getId();
    }

    private Integer getCurrentYear() {
        return LocalDateTime.now().getYear();
    }

    private static final class CosignCounts {
        final int superAdminCount;
        final int roleAdminCount;
        final List<UserRegistrationBanAcceptance> acceptances;

        CosignCounts(int superAdminCount, int roleAdminCount, List<UserRegistrationBanAcceptance> acceptances) {
            this.superAdminCount = superAdminCount;
            this.roleAdminCount = roleAdminCount;
            this.acceptances = acceptances;
        }
    }
}
