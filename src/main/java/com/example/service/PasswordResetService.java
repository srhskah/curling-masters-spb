package com.example.service;

/**
 * 密码重置：邮件发令牌改密，或站内通知管理员协助。
 */
public interface PasswordResetService {

    enum RequestOutcome {
        /** 邮件已发出（或账号不存在时的统一成功提示，避免泄露） */
        MAIL_SENT,
        /** 用户选择「请求管理员」且站内通知已发出 */
        ADMIN_NOTIFIED,
        /** 邮件路径失败（未配置/发送失败/无邮箱等），应对用户给出提示 */
        MAIL_FAILED,
        /** 无可处理（如空账号），仍应对外统一友好提示 */
        NOOP
    }

    enum TokenStatus {
        VALID,
        MISSING,
        INVALID,
        EXPIRED,
        USED
    }

    record ResetResult(TokenStatus status, Long userId) {
        public static ResetResult invalid(TokenStatus status) {
            return new ResetResult(status, null);
        }

        public static ResetResult valid(Long userId) {
            return new ResetResult(TokenStatus.VALID, userId);
        }

        public boolean isValid() {
            return status == TokenStatus.VALID && userId != null;
        }
    }

    /**
     * 通过邮件发送重置链接。失败返回 {@link RequestOutcome#MAIL_FAILED}，不静默改走管理员。
     *
     * @param account 用户名或邮箱
     * @param publicBaseUrl 站点根地址（用于拼重置链接），可空则仅在能发信时用配置项
     */
    RequestOutcome requestMailReset(String account, String publicBaseUrl);

    /**
     * 请求管理员协助重置（站内通知）。不依赖邮件服务器。
     */
    RequestOutcome requestAdminHelp(String account);

    /**
     * @deprecated 请改用 {@link #requestMailReset}；保留以免旧调用方编译失败。
     */
    @Deprecated
    default RequestOutcome requestReset(String account, String publicBaseUrl) {
        return requestMailReset(account, publicBaseUrl);
    }

    ResetResult verifyToken(String token);

    /**
     * 校验两次密码并重置；成功后令牌作废。
     *
     * @return null 表示成功；非空为错误文案
     */
    String resetPassword(String token, String newPassword, String confirmPassword);

    /** restore 无重建时表可能不存在 → 触发降级 */
    boolean tableExists();
}
