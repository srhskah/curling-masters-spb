package com.example.security.antibot;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * role=1 系统管理写接口反自动化配置（可灰度开关）。
 */
@Component
@ConfigurationProperties(prefix = "app.anti-bot")
public class AntiBotProperties {

    /** 总开关；默认关闭便于灰度 */
    private boolean enabled = false;

    private boolean fingerprintEnabled = true;
    private boolean signatureEnabled = true;
    private boolean captchaEnabled = true;
    private boolean rateLimitEnabled = true;
    private boolean actionPasswordEnabled = true;

    /** 无 reCAPTCHA key 时是否仍强制 CAPTCHA（默认否，跳过） */
    private boolean captchaRequired = false;

    private String hmacSecret = "change-me";
    private long timestampSkewSeconds = 300;

    private int writesPerMinute = 10;
    private int rateLimitStrikeWindows = 3;
    private int freezeMinutes = 10;

    /** 1 分钟内写操作超过此值触发滑块降级 */
    private int captchaTriggerPerMinute = 5;
    private double recaptchaMinScore = 0.5;
    private String recaptchaSiteKey = "";
    private String recaptchaSecretKey = "";
    private String recaptchaV2SiteKey = "";
    private String recaptchaV2SecretKey = "";
    private long captchaPassTtlSeconds = 120;

    private List<String> uaBlacklistKeywords = new ArrayList<>(Arrays.asList(
            "python", "curl", "wget", "java", "httpclient", "scrapy", "go-http-client", "okhttp"
    ));

    private List<String> protectedPathPatterns = new ArrayList<>(Arrays.asList(
            "/user/batch-add",
            "/user/edit/**",
            "/user/delete/**",
            "/user/reset-password/**",
            "/user/registration-ban/**",
            "/ops/console/**",
            "/ops/system-config/**",
            "/admin/console/**",
            "/admin/system-config/**",
            "/series/save",
            "/series/delete/**",
            "/season/save",
            "/season/delete/**",
            "/tournamentLevel/save",
            "/tournamentLevel/delete/**",
            "/notification/save",
            "/notification/delete/**",
            "/notification/pin/**",
            "/notification/reset-password/**"
    ));

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isFingerprintEnabled() {
        return fingerprintEnabled;
    }

    public void setFingerprintEnabled(boolean fingerprintEnabled) {
        this.fingerprintEnabled = fingerprintEnabled;
    }

    public boolean isSignatureEnabled() {
        return signatureEnabled;
    }

    public void setSignatureEnabled(boolean signatureEnabled) {
        this.signatureEnabled = signatureEnabled;
    }

    public boolean isCaptchaEnabled() {
        return captchaEnabled;
    }

    public void setCaptchaEnabled(boolean captchaEnabled) {
        this.captchaEnabled = captchaEnabled;
    }

    public boolean isRateLimitEnabled() {
        return rateLimitEnabled;
    }

    public void setRateLimitEnabled(boolean rateLimitEnabled) {
        this.rateLimitEnabled = rateLimitEnabled;
    }

    public boolean isActionPasswordEnabled() {
        return actionPasswordEnabled;
    }

    public void setActionPasswordEnabled(boolean actionPasswordEnabled) {
        this.actionPasswordEnabled = actionPasswordEnabled;
    }

    public boolean isCaptchaRequired() {
        return captchaRequired;
    }

    public void setCaptchaRequired(boolean captchaRequired) {
        this.captchaRequired = captchaRequired;
    }

    public String getHmacSecret() {
        return hmacSecret;
    }

    public void setHmacSecret(String hmacSecret) {
        this.hmacSecret = hmacSecret;
    }

    public long getTimestampSkewSeconds() {
        return timestampSkewSeconds;
    }

    public void setTimestampSkewSeconds(long timestampSkewSeconds) {
        this.timestampSkewSeconds = timestampSkewSeconds;
    }

    public int getWritesPerMinute() {
        return writesPerMinute;
    }

    public void setWritesPerMinute(int writesPerMinute) {
        this.writesPerMinute = writesPerMinute;
    }

    public int getRateLimitStrikeWindows() {
        return rateLimitStrikeWindows;
    }

    public void setRateLimitStrikeWindows(int rateLimitStrikeWindows) {
        this.rateLimitStrikeWindows = rateLimitStrikeWindows;
    }

    public int getFreezeMinutes() {
        return freezeMinutes;
    }

    public void setFreezeMinutes(int freezeMinutes) {
        this.freezeMinutes = freezeMinutes;
    }

    public int getCaptchaTriggerPerMinute() {
        return captchaTriggerPerMinute;
    }

    public void setCaptchaTriggerPerMinute(int captchaTriggerPerMinute) {
        this.captchaTriggerPerMinute = captchaTriggerPerMinute;
    }

    public double getRecaptchaMinScore() {
        return recaptchaMinScore;
    }

    public void setRecaptchaMinScore(double recaptchaMinScore) {
        this.recaptchaMinScore = recaptchaMinScore;
    }

    public String getRecaptchaSiteKey() {
        return recaptchaSiteKey;
    }

    public void setRecaptchaSiteKey(String recaptchaSiteKey) {
        this.recaptchaSiteKey = recaptchaSiteKey;
    }

    public String getRecaptchaSecretKey() {
        return recaptchaSecretKey;
    }

    public void setRecaptchaSecretKey(String recaptchaSecretKey) {
        this.recaptchaSecretKey = recaptchaSecretKey;
    }

    public String getRecaptchaV2SiteKey() {
        return recaptchaV2SiteKey;
    }

    public void setRecaptchaV2SiteKey(String recaptchaV2SiteKey) {
        this.recaptchaV2SiteKey = recaptchaV2SiteKey;
    }

    public String getRecaptchaV2SecretKey() {
        return recaptchaV2SecretKey;
    }

    public void setRecaptchaV2SecretKey(String recaptchaV2SecretKey) {
        this.recaptchaV2SecretKey = recaptchaV2SecretKey;
    }

    public long getCaptchaPassTtlSeconds() {
        return captchaPassTtlSeconds;
    }

    public void setCaptchaPassTtlSeconds(long captchaPassTtlSeconds) {
        this.captchaPassTtlSeconds = captchaPassTtlSeconds;
    }

    public List<String> getUaBlacklistKeywords() {
        return uaBlacklistKeywords;
    }

    public void setUaBlacklistKeywords(List<String> uaBlacklistKeywords) {
        this.uaBlacklistKeywords = uaBlacklistKeywords;
    }

    public List<String> getProtectedPathPatterns() {
        return protectedPathPatterns;
    }

    public void setProtectedPathPatterns(List<String> protectedPathPatterns) {
        this.protectedPathPatterns = protectedPathPatterns;
    }

    public boolean hasRecaptchaV3Keys() {
        return notBlank(recaptchaSiteKey) && notBlank(recaptchaSecretKey);
    }

    public boolean hasRecaptchaV2Keys() {
        return notBlank(recaptchaV2SiteKey) && notBlank(recaptchaV2SecretKey);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
