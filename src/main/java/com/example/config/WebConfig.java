package com.example.config;

import com.example.security.antibot.AdminWriteGuardInterceptor;
import com.example.security.antibot.AntiBotProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;

/**
 * Web configuration for CORS and static resources
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    /** 0=开发不缓存；生产 application-prod 设 86400，样式文件不变时减少重复读盘/压缩 CPU */
    @Value("${app.static-cache-seconds:0}")
    private int staticCacheSeconds;

    private final AdminWriteGuardInterceptor adminWriteGuardInterceptor;
    private final AntiBotProperties antiBotProperties;

    public WebConfig(AdminWriteGuardInterceptor adminWriteGuardInterceptor,
                     AntiBotProperties antiBotProperties) {
        this.adminWriteGuardInterceptor = adminWriteGuardInterceptor;
        this.antiBotProperties = antiBotProperties;
    }

    @PostConstruct
    public void init() {
        // 确保Web层使用正确的时区
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        var reg = registry.addInterceptor(adminWriteGuardInterceptor);
        if (antiBotProperties.getProtectedPathPatterns() != null
                && !antiBotProperties.getProtectedPathPatterns().isEmpty()) {
            reg.addPathPatterns(antiBotProperties.getProtectedPathPatterns().toArray(String[]::new));
        }
        // anti-bot 自身、登录登出、cookie 偏好不走写守卫
        reg.excludePathPatterns(
                "/ops/anti-bot/**",
                "/admin/anti-bot/**",
                "/login",
                "/logout",
                "/cookie/**"
        );
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        int cache = Math.max(0, staticCacheSeconds);
        // 外置 /app/static 优先（docker-compose 挂载工程根目录 static/），否则改 CSS/JS 刷新无效
        registry.addResourceHandler("/static/**")
                .addResourceLocations("file:/app/static/")
                .setCachePeriod(cache);

        registry.addResourceHandler("/css/**")
                .addResourceLocations("file:/app/static/css/")
                .setCachePeriod(cache);

        registry.addResourceHandler("/js/**")
                .addResourceLocations("file:/app/static/js/")
                .setCachePeriod(cache);

        registry.addResourceHandler("/images/**")
                .addResourceLocations("file:/app/static/images/")
                .setCachePeriod(cache);
    }

}