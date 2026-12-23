package com.example.service.impl;

import com.example.service.MailSettingsService;
import com.example.service.SystemConfigService;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

@Service
public class MailSettingsServiceImpl implements MailSettingsService {

    private static final Logger log = LoggerFactory.getLogger(MailSettingsServiceImpl.class);

    public static final String KEY_BOUND = "mail.bound";
    public static final String KEY_ENABLED = "mail.enabled";
    public static final String KEY_HOST = "mail.host";
    public static final String KEY_PORT = "mail.port";
    public static final String KEY_USERNAME = "mail.username";
    public static final String KEY_PASSWORD = "mail.password";
    public static final String KEY_FROM = "mail.from";
    public static final String KEY_STARTTLS = "mail.starttls";
    public static final String KEY_STARTTLS_REQUIRED = "mail.starttls_required";
    public static final String KEY_TTL = "mail.reset_ttl_minutes";

    private final SystemConfigService systemConfigService;

    private final boolean envEnabled;
    private final String envHost;
    private final int envPort;
    private final String envUsername;
    private final String envPassword;
    private final String envFrom;
    private final boolean envStarttls;
    private final boolean envStarttlsRequired;
    private final int envTtlMinutes;

    public MailSettingsServiceImpl(SystemConfigService systemConfigService,
                                   @Value("${app.mail.enabled:true}") boolean envEnabled,
                                   @Value("${spring.mail.host:curling-masters.cloud-ip.cc}") String envHost,
                                   @Value("${spring.mail.port:587}") int envPort,
                                   @Value("${spring.mail.username:noreply@curling-masters.cloud-ip.cc}") String envUsername,
                                   @Value("${spring.mail.password:}") String envPassword,
                                   @Value("${app.mail.from:noreply@curling-masters.cloud-ip.cc}") String envFrom,
                                   @Value("${spring.mail.properties.mail.smtp.starttls.enable:true}") boolean envStarttls,
                                   @Value("${spring.mail.properties.mail.smtp.starttls.required:false}") boolean envStarttlsRequired,
                                   @Value("${app.mail.reset-token-ttl-minutes:30}") int envTtlMinutes) {
        this.systemConfigService = systemConfigService;
        this.envEnabled = envEnabled;
        this.envHost = envHost == null ? "" : envHost.trim();
        this.envPort = envPort <= 0 ? 587 : envPort;
        this.envUsername = envUsername == null ? "" : envUsername.trim();
        this.envPassword = envPassword == null ? "" : envPassword;
        this.envFrom = (envFrom == null || envFrom.isBlank()) ? this.envUsername : envFrom.trim();
        this.envStarttls = envStarttls;
        this.envStarttlsRequired = envStarttlsRequired;
        this.envTtlMinutes = envTtlMinutes <= 0 ? 30 : envTtlMinutes;
    }

    @Override
    public Map<String, Object> getView() {
        RuntimeSettings s = resolve();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("bound", s.bound());
        view.put("enabled", s.enabled());
        view.put("host", nullToEmpty(s.host()));
        view.put("port", s.port());
        view.put("username", nullToEmpty(s.username()));
        view.put("from", nullToEmpty(s.from()));
        view.put("starttls", s.starttls());
        view.put("starttlsRequired", s.starttlsRequired());
        view.put("ttlMinutes", s.ttlMinutes());
        view.put("passwordConfigured", s.password() != null && !s.password().isBlank());
        view.put("canSend", s.enabled() && s.hasCredentials());
        view.put("source", s.bound() ? "database" : "environment");
        return view;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void save(Map<String, Object> body) {
        if (body == null) {
            throw new IllegalArgumentException("请提交邮件服务器配置");
        }
        String host = str(body.get("host"));
        if (host.isBlank()) {
            throw new IllegalArgumentException("SMTP 主机不能为空");
        }
        int port = parsePort(body.get("port"));
        String username = str(body.get("username"));
        if (username.isBlank()) {
            throw new IllegalArgumentException("认证账号不能为空");
        }
        String from = str(body.get("from"));
        if (from.isBlank()) {
            from = username;
        }
        boolean enabled = parseBool(body.get("enabled"), true);
        boolean starttls = parseBool(body.get("starttls"), port != 465);
        boolean starttlsRequired = parseBool(body.get("starttlsRequired"), false);
        int ttl = parsePositiveInt(body.get("ttlMinutes"), envTtlMinutes);

        String passwordInput = body.get("password") == null ? null : String.valueOf(body.get("password"));
        String passwordToStore;
        if (passwordInput == null || passwordInput.isBlank()) {
            // 换绑：未填密码则保留已有（库优先，否则环境变量）
            RuntimeSettings current = resolve();
            passwordToStore = current.password() == null ? "" : current.password();
        } else {
            passwordToStore = passwordInput;
        }
        if (passwordToStore.isBlank()) {
            throw new IllegalArgumentException("SMTP 密码不能为空（首次绑定必须填写）");
        }

        safeSet(KEY_BOUND, "true", "邮件服务器已在总控台绑定");
        safeSet(KEY_ENABLED, enabled ? "true" : "false", "是否启用邮件发送");
        safeSet(KEY_HOST, host, "SMTP 主机");
        safeSet(KEY_PORT, String.valueOf(port), "SMTP 端口");
        safeSet(KEY_USERNAME, username, "SMTP 认证账号");
        safeSet(KEY_PASSWORD, passwordToStore, "SMTP 认证密码");
        safeSet(KEY_FROM, from, "发件人地址");
        safeSet(KEY_STARTTLS, starttls ? "true" : "false", "SMTP STARTTLS");
        safeSet(KEY_STARTTLS_REQUIRED, starttlsRequired ? "true" : "false", "SMTP STARTTLS required");
        safeSet(KEY_TTL, String.valueOf(ttl), "密码重置链接有效分钟数");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void clearBinding() {
        safeSet(KEY_BOUND, "false", "邮件服务器绑定已清除，回退环境变量");
        safeSet(KEY_ENABLED, "");
        safeSet(KEY_HOST, "");
        safeSet(KEY_PORT, "");
        safeSet(KEY_USERNAME, "");
        safeSet(KEY_PASSWORD, "");
        safeSet(KEY_FROM, "");
        safeSet(KEY_STARTTLS, "");
        safeSet(KEY_STARTTLS_REQUIRED, "");
        safeSet(KEY_TTL, "");
    }

    @Override
    public boolean canSend() {
        RuntimeSettings s = resolve();
        return s.enabled() && s.hasCredentials();
    }

    @Override
    public RuntimeSettings resolve() {
        boolean bound = isBound();
        if (bound) {
            String host = firstNonBlank(db(KEY_HOST), envHost);
            int port = parsePositiveInt(db(KEY_PORT), envPort);
            String username = firstNonBlank(db(KEY_USERNAME), envUsername);
            String password = firstNonBlank(db(KEY_PASSWORD), envPassword);
            String from = firstNonBlank(db(KEY_FROM), envFrom, username);
            boolean enabled = parseBool(db(KEY_ENABLED), envEnabled);
            boolean starttls = parseBool(db(KEY_STARTTLS), envStarttls);
            boolean starttlsRequired = parseBool(db(KEY_STARTTLS_REQUIRED), envStarttlsRequired);
            int ttl = parsePositiveInt(db(KEY_TTL), envTtlMinutes);
            return new RuntimeSettings(enabled, host, port, username, password, from,
                    starttls, starttlsRequired, ttl, true);
        }
        return new RuntimeSettings(envEnabled, envHost, envPort, envUsername, envPassword, envFrom,
                envStarttls, envStarttlsRequired, envTtlMinutes, false);
    }

    @Override
    public JavaMailSender createSender(RuntimeSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("mail settings required");
        }
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(settings.host());
        sender.setPort(settings.port());
        sender.setUsername(settings.username());
        sender.setPassword(settings.password());
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());

        Properties props = sender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.connectiontimeout", "5000");
        props.put("mail.smtp.timeout", "5000");
        props.put("mail.smtp.writetimeout", "5000");
        if (settings.host() != null && !settings.host().isBlank()) {
            props.put("mail.smtp.ssl.trust", settings.host());
        }
        if (settings.port() == 465) {
            props.put("mail.smtp.ssl.enable", "true");
            props.put("mail.smtp.starttls.enable", "false");
            props.put("mail.smtp.starttls.required", "false");
        } else {
            props.put("mail.smtp.ssl.enable", "false");
            props.put("mail.smtp.starttls.enable", String.valueOf(settings.starttls()));
            props.put("mail.smtp.starttls.required", String.valueOf(settings.starttlsRequired()));
        }
        return sender;
    }

    @Override
    public String sendTest(String toEmail) {
        String to = toEmail == null ? "" : toEmail.trim();
        if (to.isBlank() || !to.contains("@")) {
            return "请填写有效的测试收件邮箱";
        }
        RuntimeSettings settings = resolve();
        if (!settings.enabled()) {
            return "邮件发送已关闭，请先启用";
        }
        if (!settings.hasCredentials()) {
            return "邮件服务器未完整配置（需要主机、账号与密码）";
        }
        try {
            JavaMailSender sender = createSender(settings);
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            String from = (settings.from() == null || settings.from().isBlank())
                    ? settings.username() : settings.from();
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject("【Curling Masters】邮件服务器测试");
            helper.setText("这是一封来自总控台的测试邮件。\n\n"
                    + "SMTP: " + settings.host() + ":" + settings.port() + "\n"
                    + "发件人: " + from + "\n"
                    + "若您收到此信，说明绑定配置可用。\n", false);
            sender.send(message);
            return null;
        } catch (Exception ex) {
            log.warn("mail test send failed to={}: {}", to, ex.toString());
            String msg = ex.getMessage();
            return (msg == null || msg.isBlank()) ? "发送失败，请检查主机/端口/账号/密码与网络" : ("发送失败：" + msg);
        }
    }

    private boolean isBound() {
        String v = db(KEY_BOUND);
        return v != null && ("true".equalsIgnoreCase(v.trim()) || "1".equals(v.trim()));
    }

    private String db(String key) {
        try {
            return systemConfigService.getConfigValue(key, null);
        } catch (Exception ex) {
            log.debug("read system_config {} failed: {}", key, ex.toString());
            return null;
        }
    }

    private void safeSet(String key, String value) {
        safeSet(key, value, null);
    }

    private void safeSet(String key, String value, String description) {
        try {
            systemConfigService.setConfigValue(key, value, description);
        } catch (Exception ex) {
            log.warn("write system_config {} failed: {}", key, ex.toString());
            throw new IllegalStateException("无法写入系统配置（system_config 可能不存在），请确认库已迁移后再绑定", ex);
        }
    }

    private static String str(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static int parsePort(Object raw) {
        int port = parsePositiveInt(raw, 587);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("SMTP 端口无效");
        }
        return port;
    }

    private static int parsePositiveInt(Object raw, int defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            String s = String.valueOf(raw).trim();
            if (s.isEmpty()) {
                return defaultValue;
            }
            int n = Integer.parseInt(s);
            return n <= 0 ? defaultValue : n;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static boolean parseBool(Object raw, boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) {
            return defaultValue;
        }
        if ("true".equalsIgnoreCase(s) || "1".equals(s) || "yes".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s)) {
            return true;
        }
        if ("false".equalsIgnoreCase(s) || "0".equals(s) || "no".equalsIgnoreCase(s) || "off".equalsIgnoreCase(s)) {
            return false;
        }
        return defaultValue;
    }
}
