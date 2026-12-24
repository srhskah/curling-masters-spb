package com.example.security.antibot;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.Map;

/**
 * 向已登录用户页面注入 anti-bot challenge（超管也注入以便页面脚本可用，但守卫不拦超管）。
 */
@ControllerAdvice
public class AntiBotModelAdvice {

    private final AntiBotChallengeService challengeService;
    private final AntiBotProperties properties;

    public AntiBotModelAdvice(AntiBotChallengeService challengeService, AntiBotProperties properties) {
        this.challengeService = challengeService;
        this.properties = properties;
    }

    @ModelAttribute("antiBotEnabled")
    public boolean antiBotEnabled() {
        return properties.isEnabled();
    }

    @ModelAttribute("antiBotChallenge")
    public Map<String, Object> antiBotChallenge(HttpServletRequest request) {
        if (!properties.isEnabled() || !isAuthenticatedUser()) {
            return null;
        }
        // 仅 HTML 页面 GET 注入，避免 REST/写请求空耗 nonce
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            return null;
        }
        String uri = request.getRequestURI();
        if (uri != null && (uri.contains("/anti-bot/") || uri.startsWith("/actuator"))) {
            return null;
        }
        String accept = request.getHeader("Accept");
        if (accept != null && accept.contains("application/json") && !accept.contains("text/html")) {
            return null;
        }
        HttpSession session = request.getSession(true);
        return challengeService.issueChallenge(session.getId());
    }

    private static boolean isAuthenticatedUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        Object principal = auth.getPrincipal();
        if (principal == null || (principal instanceof String s && "anonymousUser".equals(s))) {
            return false;
        }
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (a != null && "ROLE_ANONYMOUS".equals(a.getAuthority())) {
                return false;
            }
        }
        return true;
    }
}
