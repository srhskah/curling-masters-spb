package com.example.security.antibot;

import com.example.entity.CustomUserDetails;
import com.example.entity.User;
import com.example.service.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 校验 X-Action-Password；从数据库读取哈希。
 * 支持明文头或 {@code b64:} + Base64(UTF-8) 编码（避免非 ASCII 头被丢弃）。
 * 密码明文不入日志、不入 URL。
 */
@Component
public class ActionPasswordVerifier {

    public static final String HEADER = "X-Action-Password";

    public enum VerifyResult {
        OK,
        MISSING,
        NO_USER,
        NO_HASH,
        MISMATCH,
        BAD_ENCODING
    }

    private static final Logger log = LoggerFactory.getLogger(ActionPasswordVerifier.class);

    private final PasswordEncoder passwordEncoder;
    private final UserService userService;

    public ActionPasswordVerifier(PasswordEncoder passwordEncoder, UserService userService) {
        this.passwordEncoder = passwordEncoder;
        this.userService = userService;
    }

    public boolean verifyHeader(String actionPasswordHeader) {
        return verify(actionPasswordHeader) == VerifyResult.OK;
    }

    public VerifyResult verify(String actionPasswordHeader) {
        if (!StringUtils.hasText(actionPasswordHeader)) {
            return VerifyResult.MISSING;
        }
        String plain;
        try {
            plain = decodePasswordHeader(actionPasswordHeader.trim());
        } catch (IllegalArgumentException e) {
            log.warn("anti-bot action password header encoding invalid");
            return VerifyResult.BAD_ENCODING;
        }
        if (!StringUtils.hasText(plain)) {
            return VerifyResult.MISSING;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof CustomUserDetails cud)) {
            return VerifyResult.NO_USER;
        }
        Long userId = cud.getId();
        if (userId == null) {
            return VerifyResult.NO_USER;
        }
        User dbUser = userService.getById(userId);
        if (dbUser == null) {
            return VerifyResult.NO_USER;
        }
        if (!StringUtils.hasText(dbUser.getPassword())) {
            log.warn("anti-bot action password: empty hash for userId={}", userId);
            return VerifyResult.NO_HASH;
        }
        if (!passwordEncoder.matches(plain, dbUser.getPassword())) {
            log.warn("anti-bot action password mismatch userId={} headerLen={}",
                    userId, actionPasswordHeader.length());
            return VerifyResult.MISMATCH;
        }
        return VerifyResult.OK;
    }

    static String decodePasswordHeader(String raw) {
        if (raw.startsWith("b64:")) {
            byte[] decoded = Base64.getDecoder().decode(raw.substring(4));
            return new String(decoded, StandardCharsets.UTF_8);
        }
        return raw;
    }
}
