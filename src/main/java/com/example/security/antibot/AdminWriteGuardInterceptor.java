package com.example.security.antibot;

import com.example.entity.CustomUserDetails;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 已登录非超管写接口五维守卫（指纹 / 限流 / 签名 / 人机 / 高危二次密码）。
 * 超管（ROLE_SUPER_ADMIN）仍旁路；普管（ROLE_ADMIN）既有限制不削弱。
 */
@Component
public class AdminWriteGuardInterceptor implements HandlerInterceptor {

    public static final String HDR_NONCE = "X-Anti-Bot-Nonce";
    public static final String HDR_TS = "X-Anti-Bot-Timestamp";
    public static final String HDR_SIG = "X-Anti-Bot-Signature";
    public static final String HDR_RECAPTCHA = "X-Recaptcha-Token";
    public static final String HDR_CAPTCHA_PASS = "X-Captcha-Pass";

    private static final Logger log = LoggerFactory.getLogger(AdminWriteGuardInterceptor.class);

    private final AntiBotProperties properties;
    private final AntiBotChallengeService challengeService;
    private final AntiBotRateLimitService rateLimitService;
    private final RecaptchaVerificationService recaptchaVerificationService;
    private final ActionPasswordVerifier actionPasswordVerifier;
    private final ObjectMapper objectMapper;

    public AdminWriteGuardInterceptor(AntiBotProperties properties,
                                      AntiBotChallengeService challengeService,
                                      AntiBotRateLimitService rateLimitService,
                                      RecaptchaVerificationService recaptchaVerificationService,
                                      ActionPasswordVerifier actionPasswordVerifier,
                                      ObjectMapper objectMapper) {
        this.properties = properties;
        this.challengeService = challengeService;
        this.rateLimitService = rateLimitService;
        this.recaptchaVerificationService = recaptchaVerificationService;
        this.actionPasswordVerifier = actionPasswordVerifier;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!properties.isEnabled()) {
            return true;
        }
        String method = request.getMethod();
        if (method == null) {
            return true;
        }
        String m = method.toUpperCase(Locale.ROOT);
        if (!("POST".equals(m) || "PUT".equals(m) || "DELETE".equals(m) || "PATCH".equals(m))) {
            return true;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || isAnonymous(auth)) {
            return true;
        }
        if (isSuperAdmin(auth)) {
            // 超管旁路；普管与普通用户均走守卫
            return true;
        }
        Long userId = null;
        if (auth.getPrincipal() instanceof CustomUserDetails cud) {
            userId = cud.getId();
        }

        if (properties.isFingerprintEnabled() && !passFingerprint(request)) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "FINGERPRINT_REJECTED",
                    "请求指纹校验失败");
            return false;
        }

        if (properties.isRateLimitEnabled()) {
            if (rateLimitService.isFrozen(userId)) {
                int retry = (int) Math.max(1, rateLimitService.freezeRemainingSeconds(userId));
                response.setHeader("Retry-After", String.valueOf(retry));
                writeError(response, 429, "WRITE_FROZEN",
                        "检测到异常自动化操作，写权限已临时冻结，请稍后再试");
                return false;
            }
            Integer retryAfter = rateLimitService.recordAndCheck(userId);
            if (retryAfter != null) {
                response.setHeader("Retry-After", String.valueOf(retryAfter));
                writeError(response, 429, "RATE_LIMITED",
                        "检测到异常自动化操作，请稍后再试");
                return false;
            }
        }

        if (properties.isSignatureEnabled()) {
            // multipart：与前端 FormData 约定一律按空 body 验签（缓存 body 会破坏参数绑定）
            byte[] body = isMultipart(request) ? new byte[0] : readBody(request);
            String sessionId = sessionId(request);
            String path = request.getRequestURI();
            boolean ok = challengeService.verifySignature(
                    sessionId,
                    m,
                    path,
                    body,
                    header(request, HDR_NONCE),
                    header(request, HDR_TS),
                    header(request, HDR_SIG));
            if (!ok) {
                writeError(response, HttpServletResponse.SC_FORBIDDEN, "SIGNATURE_INVALID",
                        "动态签名校验失败，请刷新页面后重试");
                return false;
            }
        }

        if (properties.isCaptchaEnabled() && !recaptchaVerificationService.shouldSkipCaptchaChecks()) {
            String pass = header(request, HDR_CAPTCHA_PASS);
            boolean passOk = recaptchaVerificationService.isValidCaptchaPass(pass);
            int recent = rateLimitService.writesInLastMinute(userId);
            boolean needChallenge = recent > properties.getCaptchaTriggerPerMinute();
            if (needChallenge && !passOk) {
                writeError(response, HttpServletResponse.SC_FORBIDDEN, "CAPTCHA_REQUIRED",
                        "操作过于频繁，请完成人机验证后再试");
                return false;
            }
            if (passOk) {
                recaptchaVerificationService.consumeCaptchaPass(pass);
            } else {
                String token = header(request, HDR_RECAPTCHA);
                if (!recaptchaVerificationService.verifyV3(token, request.getRemoteAddr())) {
                    writeError(response, HttpServletResponse.SC_FORBIDDEN, "CAPTCHA_FAILED",
                            "人机验证未通过");
                    return false;
                }
            }
        }

        if (properties.isActionPasswordEnabled() && handler instanceof HandlerMethod hm) {
            RequireActionPassword ann = hm.getMethodAnnotation(RequireActionPassword.class);
            if (ann == null) {
                ann = hm.getBeanType().getAnnotation(RequireActionPassword.class);
            }
            if (ann != null) {
                String pwd = header(request, ActionPasswordVerifier.HEADER);
                // 部分环境会改写头名大小写；再尝试常见别名
                if (!StringUtils.hasText(pwd)) {
                    pwd = header(request, "x-action-password");
                }
                ActionPasswordVerifier.VerifyResult vr = actionPasswordVerifier.verify(pwd);
                if (vr != ActionPasswordVerifier.VerifyResult.OK) {
                    String code = switch (vr) {
                        case MISSING -> "ACTION_PASSWORD_REQUIRED";
                        case MISMATCH -> "ACTION_PASSWORD_MISMATCH";
                        case NO_HASH -> "ACTION_PASSWORD_NO_HASH";
                        case NO_USER -> "ACTION_PASSWORD_NO_USER";
                        case BAD_ENCODING -> "ACTION_PASSWORD_BAD_ENCODING";
                        default -> "ACTION_PASSWORD_REQUIRED";
                    };
                    String msg = switch (vr) {
                        case MISSING -> "高危操作需要二次确认登录密码";
                        case MISMATCH -> "二次确认密码不正确";
                        case NO_HASH -> "无法校验密码（账号哈希缺失），请联系超管";
                        case NO_USER -> "无法识别当前登录用户";
                        case BAD_ENCODING -> "密码头编码无效，请刷新后重试";
                        default -> "高危操作需要二次确认登录密码";
                    };
                    writeError(response, HttpServletResponse.SC_FORBIDDEN, code, msg);
                    return false;
                }
            }
        }

        return true;
    }

    private boolean passFingerprint(HttpServletRequest request) {
        String ua = header(request, "User-Agent");
        if (!StringUtils.hasText(ua)) {
            return false;
        }
        String uaLower = ua.toLowerCase(Locale.ROOT);
        for (String kw : properties.getUaBlacklistKeywords()) {
            if (kw != null && !kw.isBlank() && uaLower.contains(kw.toLowerCase(Locale.ROOT))) {
                log.debug("anti-bot UA blacklist hit");
                return false;
            }
        }
        if (!StringUtils.hasText(header(request, "Sec-Fetch-Mode"))
                || !StringUtils.hasText(header(request, "Sec-Fetch-Site"))
                || !StringUtils.hasText(header(request, "Sec-Fetch-Dest"))) {
            return false;
        }
        String referer = header(request, "Referer");
        if (!StringUtils.hasText(referer)) {
            return false;
        }
        try {
            URI ref = URI.create(referer);
            String refHost = ref.getHost();
            if (refHost == null) {
                return false;
            }
            String reqHost = request.getServerName();
            if (refHost.equalsIgnoreCase(reqHost)) {
                return true;
            }
            // 兼容反向代理 / 配置的对外域名
            String xfHost = header(request, "X-Forwarded-Host");
            if (StringUtils.hasText(xfHost)) {
                String first = xfHost.split(",")[0].trim();
                if (first.contains(":")) {
                    first = first.substring(0, first.indexOf(':'));
                }
                if (refHost.equalsIgnoreCase(first)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isAnonymous(Authentication auth) {
        Object principal = auth.getPrincipal();
        if (principal == null) {
            return true;
        }
        if (principal instanceof String s && "anonymousUser".equals(s)) {
            return true;
        }
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (a != null && "ROLE_ANONYMOUS".equals(a.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSuperAdmin(Authentication auth) {
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (a != null && "ROLE_SUPER_ADMIN".equals(a.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    private static String sessionId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null ? session.getId() : "anon";
    }

    private static String header(HttpServletRequest request, String name) {
        String v = request.getHeader(name);
        return v == null ? "" : v.trim();
    }

    private static boolean isMultipart(HttpServletRequest request) {
        String ct = request.getContentType();
        return ct != null && ct.toLowerCase(Locale.ROOT).startsWith("multipart/");
    }

    /**
     * Security / 框架常再包一层 RequestWrapper；不能只对最外层做 instanceof。
     */
    private static byte[] readBody(HttpServletRequest request) {
        ServletRequest current = request;
        while (current != null) {
            if (current instanceof CachedBodyHttpServletRequest cached) {
                return cached.getCachedBody();
            }
            if (current instanceof HttpServletRequestWrapper wrapper) {
                current = wrapper.getRequest();
            } else {
                break;
            }
        }
        return new byte[0];
    }

    private void writeError(HttpServletResponse response, int status, String code, String message) throws Exception {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", code);
        body.put("message", message);
        objectMapper.writeValue(response.getWriter(), body);
    }
}
