package com.example.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.entity.PasswordResetToken;
import com.example.entity.User;
import com.example.mapper.PasswordResetTokenMapper;
import com.example.service.INotificationService;
import com.example.service.MailSettingsService;
import com.example.service.PasswordResetService;
import com.example.service.UserService;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

@Service
public class PasswordResetServiceImpl implements PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetServiceImpl.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final PasswordResetTokenMapper tokenMapper;
    private final UserService userService;
    private final INotificationService notificationService;
    private final JdbcTemplate jdbcTemplate;
    private final MailSettingsService mailSettingsService;
    private final String configuredPublicBaseUrl;

    public PasswordResetServiceImpl(PasswordResetTokenMapper tokenMapper,
                                    UserService userService,
                                    INotificationService notificationService,
                                    JdbcTemplate jdbcTemplate,
                                    MailSettingsService mailSettingsService,
                                    @Value("${app.public-base-url:}") String configuredPublicBaseUrl) {
        this.tokenMapper = tokenMapper;
        this.userService = userService;
        this.notificationService = notificationService;
        this.jdbcTemplate = jdbcTemplate;
        this.mailSettingsService = mailSettingsService;
        this.configuredPublicBaseUrl = configuredPublicBaseUrl == null ? "" : configuredPublicBaseUrl.trim();
    }

    @Override
    public RequestOutcome requestMailReset(String account, String publicBaseUrl) {
        String cleaned = account == null ? "" : account.trim();
        if (cleaned.isEmpty()) {
            return RequestOutcome.NOOP;
        }
        try {
            User user = findUserByAccount(cleaned);
            if (user == null) {
                // 不泄露是否存在
                return RequestOutcome.MAIL_SENT;
            }
            if (!tableExists()) {
                log.info("password_reset_token missing, mail reset unavailable");
                return RequestOutcome.MAIL_FAILED;
            }
            if (!canSendMail()) {
                return RequestOutcome.MAIL_FAILED;
            }
            String email = user.getEmail();
            if (email == null || email.isBlank()) {
                return RequestOutcome.MAIL_FAILED;
            }

            invalidateUnusedTokens(user.getId());

            MailSettingsService.RuntimeSettings mail = mailSettingsService.resolve();
            int ttlMinutes = mail.ttlMinutes() <= 0 ? 30 : mail.ttlMinutes();

            String rawToken = generateRawToken();
            String hash = sha256Hex(rawToken);
            LocalDateTime now = LocalDateTime.now();
            PasswordResetToken row = new PasswordResetToken();
            row.setUserId(user.getId());
            row.setTokenHash(hash);
            row.setEmail(email.trim());
            row.setExpiresAt(now.plusMinutes(ttlMinutes));
            row.setUsedAt(null);
            row.setCreatedAt(now);
            tokenMapper.insert(row);

            String base = resolveBaseUrl(publicBaseUrl);
            String resetLink = base + "/user/reset-by-token?token=" + rawToken;
            boolean sent = sendResetMail(mail, email.trim(), user.getUsername(), resetLink, ttlMinutes);
            if (!sent) {
                return RequestOutcome.MAIL_FAILED;
            }
            return RequestOutcome.MAIL_SENT;
        } catch (Exception ex) {
            log.warn("requestMailReset failed for account={}: {}", cleaned, ex.toString());
            return RequestOutcome.MAIL_FAILED;
        }
    }

    @Override
    public RequestOutcome requestAdminHelp(String account) {
        String cleaned = account == null ? "" : account.trim();
        if (cleaned.isEmpty()) {
            return RequestOutcome.NOOP;
        }
        try {
            User user = findUserByAccount(cleaned);
            if (user == null) {
                // 不泄露是否存在：对外仍提示已提交
                return RequestOutcome.ADMIN_NOTIFIED;
            }
            return notifyAdmins(user.getId());
        } catch (Exception ex) {
            log.warn("requestAdminHelp failed for account={}: {}", cleaned, ex.toString());
            return RequestOutcome.NOOP;
        }
    }

    @Override
    public ResetResult verifyToken(String token) {
        if (token == null || token.isBlank()) {
            return ResetResult.invalid(TokenStatus.MISSING);
        }
        if (token.length() < 16 || token.length() > 128) {
            return ResetResult.invalid(TokenStatus.INVALID);
        }
        if (!tableExists()) {
            return ResetResult.invalid(TokenStatus.INVALID);
        }
        try {
            String hash = sha256Hex(token.trim());
            PasswordResetToken row = tokenMapper.selectOne(Wrappers.<PasswordResetToken>lambdaQuery()
                    .eq(PasswordResetToken::getTokenHash, hash)
                    .last("LIMIT 1"));
            if (row == null) {
                return ResetResult.invalid(TokenStatus.INVALID);
            }
            if (row.getUsedAt() != null) {
                return ResetResult.invalid(TokenStatus.USED);
            }
            if (row.getExpiresAt() == null || !row.getExpiresAt().isAfter(LocalDateTime.now())) {
                return ResetResult.invalid(TokenStatus.EXPIRED);
            }
            if (row.getUserId() == null) {
                return ResetResult.invalid(TokenStatus.INVALID);
            }
            return ResetResult.valid(row.getUserId());
        } catch (Exception ex) {
            log.warn("verifyToken failed: {}", ex.toString());
            return ResetResult.invalid(TokenStatus.INVALID);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String resetPassword(String token, String newPassword, String confirmPassword) {
        if (newPassword == null || newPassword.length() < 6) {
            return "密码至少 6 位";
        }
        if (!Objects.equals(newPassword, confirmPassword)) {
            return "两次输入的密码不一致";
        }
        ResetResult verified = verifyToken(token);
        if (!verified.isValid()) {
            return tokenErrorMessage(verified.status());
        }
        try {
            userService.resetPassword(verified.userId(), newPassword);
            String hash = sha256Hex(token.trim());
            PasswordResetToken row = tokenMapper.selectOne(Wrappers.<PasswordResetToken>lambdaQuery()
                    .eq(PasswordResetToken::getTokenHash, hash)
                    .last("LIMIT 1"));
            if (row != null) {
                row.setUsedAt(LocalDateTime.now());
                tokenMapper.updateById(row);
            }
            return null;
        } catch (RuntimeException ex) {
            String msg = ex.getMessage();
            return (msg == null || msg.isBlank()) ? "重置失败，请稍后重试" : msg;
        } catch (Exception ex) {
            log.warn("resetPassword failed: {}", ex.toString());
            return "重置失败，请稍后重试";
        }
    }

    @Override
    public boolean tableExists() {
        try {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    Integer.class,
                    "password_reset_token");
            return count != null && count > 0;
        } catch (Exception ex) {
            log.debug("tableExists check failed: {}", ex.toString());
            return false;
        }
    }

    // --- package-visible helpers for unit tests ---

    public static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(dig);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String generateRawToken() {
        byte[] buf = new byte[32];
        SECURE_RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    public static String tokenErrorMessage(TokenStatus status) {
        if (status == null) {
            return "重置链接无效";
        }
        return switch (status) {
            case MISSING -> "缺少重置令牌";
            case EXPIRED -> "重置链接已过期，请重新申请";
            case USED -> "重置链接已使用，请重新申请";
            default -> "重置链接无效或已失效";
        };
    }

    private boolean canSendMail() {
        try {
            return mailSettingsService != null && mailSettingsService.canSend();
        } catch (Exception ex) {
            log.debug("canSendMail check failed: {}", ex.toString());
            return false;
        }
    }

    private RequestOutcome notifyAdmins(Long userId) {
        try {
            notificationService.sendForgotPasswordNotification(userId);
            return RequestOutcome.ADMIN_NOTIFIED;
        } catch (IllegalStateException ex) {
            // 已有待处理请求等：仍视为已提交
            log.info("admin help notification: {}", ex.getMessage());
            return RequestOutcome.ADMIN_NOTIFIED;
        } catch (Exception ex) {
            log.warn("admin help notification failed userId={}: {}", userId, ex.toString());
            return RequestOutcome.NOOP;
        }
    }

    private User findUserByAccount(String account) {
        // 含 @ 优先按邮箱；否则先用户名再邮箱
        if (account.contains("@")) {
            User byEmail = findByEmail(account);
            if (byEmail != null) {
                return byEmail;
            }
            return userService.findByUsername(account);
        }
        User byName = userService.findByUsername(account);
        if (byName != null) {
            return byName;
        }
        return findByEmail(account);
    }

    private User findByEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        try {
            List<User> list = userService.lambdaQuery()
                    .eq(User::getEmail, email.trim())
                    .last("LIMIT 1")
                    .list();
            if (list == null || list.isEmpty()) {
                return null;
            }
            return list.get(0);
        } catch (Exception ex) {
            log.debug("findByEmail failed: {}", ex.toString());
            return null;
        }
    }

    private void invalidateUnusedTokens(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            List<PasswordResetToken> unused = tokenMapper.selectList(Wrappers.<PasswordResetToken>lambdaQuery()
                    .eq(PasswordResetToken::getUserId, userId)
                    .isNull(PasswordResetToken::getUsedAt));
            if (unused == null || unused.isEmpty()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            for (PasswordResetToken t : unused) {
                if (t == null || t.getId() == null) {
                    continue;
                }
                t.setUsedAt(now);
                tokenMapper.updateById(t);
            }
        } catch (Exception ex) {
            log.warn("invalidateUnusedTokens failed userId={}: {}", userId, ex.toString());
        }
    }

    private String resolveBaseUrl(String requestBase) {
        if (configuredPublicBaseUrl != null && !configuredPublicBaseUrl.isBlank()) {
            return trimTrailingSlash(configuredPublicBaseUrl);
        }
        if (requestBase != null && !requestBase.isBlank()) {
            return trimTrailingSlash(requestBase);
        }
        return "";
    }

    private static String trimTrailingSlash(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private boolean sendResetMail(MailSettingsService.RuntimeSettings mail,
                                  String to,
                                  String username,
                                  String resetLink,
                                  int ttlMinutes) {
        try {
            JavaMailSender mailSender = mailSettingsService.createSender(mail);
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            String from = (mail.from() == null || mail.from().isBlank()) ? mail.username() : mail.from();
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject("【Curling Masters】重置密码");
            String safeName = username == null ? "用户" : username;
            String text = "您好，" + safeName + "：\n\n"
                    + "请在 " + ttlMinutes + " 分钟内点击以下链接重置密码：\n"
                    + resetLink + "\n\n"
                    + "如非本人操作，请忽略本邮件。\n";
            String html = "<p>您好，<strong>" + escapeHtml(safeName) + "</strong>：</p>"
                    + "<p>请在 <strong>" + ttlMinutes + "</strong> 分钟内点击以下链接重置密码：</p>"
                    + "<p><a href=\"" + escapeHtml(resetLink) + "\">" + escapeHtml(resetLink) + "</a></p>"
                    + "<p>如非本人操作，请忽略本邮件。</p>";
            helper.setText(text, html);
            mailSender.send(message);
            return true;
        } catch (Exception ex) {
            log.warn("sendResetMail to={} failed: {}", to, ex.toString());
            return false;
        }
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
