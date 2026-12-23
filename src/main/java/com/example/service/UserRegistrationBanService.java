package com.example.service;

import com.example.entity.UserRegistrationBan;

import java.util.List;
import java.util.Map;

/**
 * 用户禁止报名服务
 */
public interface UserRegistrationBanService {

    /** 会签生效所需超级管理员签字数 */
    int REQUIRED_SUPER_ADMIN_SIGNS = 1;
    /** 会签生效所需普通管理员签字数 */
    int REQUIRED_ROLE_ADMIN_SIGNS = 3;

    /**
     * 禁止报名类型枚举
     */
    enum BanType {
        FUTURE_TOURNAMENTS_BY_LEVEL("往后N届特定等级赛事"),
        FUTURE_SERIES_ALL("往后N个系列所有赛事"),
        SEASON_ALL_BY_LEVEL("本赛季特定等级所有赛事"),
        SEASON_ALL("本赛季所有赛事"),
        YEAR_ALL("本年度所有赛事");

        private final String description;

        BanType(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    /**
     * 创建禁止报名记录
     */
    UserRegistrationBan createBan(Long userId, String banType, String targetLevelCode,
                                  Long targetSeasonId, Integer targetYear, Integer banCount,
                                  Boolean banFinalTournament, String reason, Long adminUserId,
                                  String signature);

    /**
     * 批量创建禁止报名记录。
     * <ul>
     *   <li>超级管理员：可禁止任意用户，立即生效</li>
     *   <li>普通管理员：仅可禁止普通用户；须电子签名，待 1 名超管 + 至少 3 名普通管理员会签后生效</li>
     * </ul>
     */
    List<UserRegistrationBan> createBans(List<Long> userIds, String banType, String targetLevelCode,
                                          Long targetSeasonId, Integer targetYear, Integer banCount,
                                          Boolean banFinalTournament, String reason, Long adminUserId,
                                          String signature);

    /**
     * 对禁止报名记录会签验收；凑齐后自动生效。
     */
    Map<String, Object> signBan(Long banId, String signature, Long adminUserId);

    /**
     * 检查用户是否被禁止报名指定赛事（仅已生效记录）
     */
    boolean isUserBannedForTournament(Long userId, Long tournamentId);

    /**
     * 获取用户的禁止报名记录（含会签进度）
     */
    List<UserRegistrationBan> getUserBans(Long userId);

    /**
     * 获取所有禁止报名记录（含会签进度）
     */
    List<UserRegistrationBan> getAllBans();

    /**
     * 解除禁止报名
     */
    void removeBan(Long banId, Long adminUserId);

    /**
     * 检查禁止报名是否对指定赛事生效（须记录已生效，且类型范围命中）
     */
    boolean isBanActive(UserRegistrationBan ban, Long tournamentId);
}
