package com.example.security.antibot;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/**
 * 为受保护写请求缓存 body，供 HMAC 验签与 Controller 重复读取。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AntiBotBodyCachingFilter extends OncePerRequestFilter {

    private final AntiBotProperties properties;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public AntiBotBodyCachingFilter(AntiBotProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.isEnabled() || !properties.isSignatureEnabled()) {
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
        // multipart 不能预先读 body，否则 Spring 无法解析 @RequestParam / 文件上传
        String ct = request.getContentType();
        if (ct != null && ct.toLowerCase(Locale.ROOT).startsWith("multipart/")) {
            return true;
        }
        String path = request.getRequestURI();
        if (path == null) {
            return true;
        }
        for (String pattern : properties.getProtectedPathPatterns()) {
            if (pathMatcher.match(pattern, path)) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (request instanceof CachedBodyHttpServletRequest) {
            filterChain.doFilter(request, response);
            return;
        }
        filterChain.doFilter(new CachedBodyHttpServletRequest(request), response);
    }
}
