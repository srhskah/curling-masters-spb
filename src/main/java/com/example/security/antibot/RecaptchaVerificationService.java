package com.example.security.antibot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Google reCAPTCHA v3 / v2 校验；无密钥且未强制时跳过。
 */
@Service
public class RecaptchaVerificationService {

    private static final Logger log = LoggerFactory.getLogger(RecaptchaVerificationService.class);
    private static final String SITEVERIFY = "https://www.google.com/recaptcha/api/siteverify";

    private final AntiBotProperties properties;
    private final RestClient restClient;
    private final ConcurrentHashMap<String, Long> captchaPassTickets = new ConcurrentHashMap<>();

    public RecaptchaVerificationService(AntiBotProperties properties) {
        this.properties = properties;
        this.restClient = RestClient.create();
    }

    public boolean shouldSkipCaptchaChecks() {
        if (!properties.isCaptchaEnabled()) {
            return true;
        }
        if (!properties.hasRecaptchaV3Keys() && !properties.isCaptchaRequired()) {
            return true;
        }
        return false;
    }

    public boolean verifyV3(String token, String remoteIp) {
        if (shouldSkipCaptchaChecks()) {
            return true;
        }
        if (!properties.hasRecaptchaV3Keys()) {
            return !properties.isCaptchaRequired();
        }
        if (!StringUtils.hasText(token)) {
            return false;
        }
        Map<?, ?> body = siteVerify(properties.getRecaptchaSecretKey(), token, remoteIp);
        if (body == null || !Boolean.TRUE.equals(body.get("success"))) {
            return false;
        }
        Object scoreObj = body.get("score");
        double score = 0;
        if (scoreObj instanceof Number n) {
            score = n.doubleValue();
        }
        return score >= properties.getRecaptchaMinScore();
    }

    public boolean verifyV2(String token, String remoteIp) {
        if (!properties.hasRecaptchaV2Keys()) {
            // 无 v2 key：接受「前端二次挑战」后由本服务发的 pass ticket 路径
            return false;
        }
        if (!StringUtils.hasText(token)) {
            return false;
        }
        Map<?, ?> body = siteVerify(properties.getRecaptchaV2SecretKey(), token, remoteIp);
        return body != null && Boolean.TRUE.equals(body.get("success"));
    }

    public String issueCaptchaPass(Long userId) {
        String ticket = "cp_" + userId + "_" + java.util.UUID.randomUUID().toString().replace("-", "");
        long exp = System.currentTimeMillis() + properties.getCaptchaPassTtlSeconds() * 1000L;
        captchaPassTickets.put(ticket, exp);
        return ticket;
    }

    public boolean consumeCaptchaPass(String ticket) {
        if (!StringUtils.hasText(ticket)) {
            return false;
        }
        Long exp = captchaPassTickets.remove(ticket);
        return exp != null && exp >= System.currentTimeMillis();
    }

    public boolean isValidCaptchaPass(String ticket) {
        if (!StringUtils.hasText(ticket)) {
            return false;
        }
        Long exp = captchaPassTickets.get(ticket);
        return exp != null && exp >= System.currentTimeMillis();
    }

    @SuppressWarnings("unchecked")
    private Map<?, ?> siteVerify(String secret, String token, String remoteIp) {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("secret", secret);
            form.add("response", token);
            if (StringUtils.hasText(remoteIp)) {
                form.add("remoteip", remoteIp);
            }
            return restClient.post()
                    .uri(SITEVERIFY)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Map.class);
        } catch (Exception e) {
            log.warn("reCAPTCHA siteverify failed: {}", e.getMessage());
            return null;
        }
    }
}
