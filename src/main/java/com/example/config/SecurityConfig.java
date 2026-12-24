package com.example.config;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.example.entity.CustomUserDetails;
import com.example.entity.User;
import com.example.service.UserService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.configuration.WebSecurityCustomizer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.util.function.Supplier;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    private final UserService userService;

    public SecurityConfig(UserService userService) {
        this.userService = userService;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService() {
        return username -> {
            System.out.println("DEBUG: Attempting to login user: " + username);
            QueryWrapper<User> queryWrapper = new QueryWrapper<>();
            queryWrapper.eq("username", username);
            User user = userService.getOne(queryWrapper);

            if (user == null) {
                System.out.println("DEBUG: User not found: " + username);
                throw new UsernameNotFoundException("用户不存在");
            }

            System.out.println("DEBUG: User found: " + user.getUsername() + ", role: " + user.getRole());

            String role = switch (user.getRole()) {
                case 0 -> "ROLE_SUPER_ADMIN";
                case 1 -> "ROLE_ADMIN";
                default -> "ROLE_USER";
            };

            System.out.println("DEBUG: Creating CustomUserDetails with role: " + role);

            return new CustomUserDetails(user);
        };
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(authz -> authz
                // docker 健康检查等需要匿名访问（用 Ant matcher，避免 MVC matcher 匹配不到）
                .requestMatchers(new AntPathRequestMatcher("/actuator/**")).permitAll()
                .requestMatchers(
                        "/",
                        "/ranking", "/ranking/**",
                        "/medals",
                        "/h2h", "/h2h/**",
                        "/season/list", "/season/detail/**",
                        "/tournament/list", "/tournament/detail/**",
                        "/tnd/**",
                        "/user/login", "/user/register", "/user/change-password", "/user/forgot-password",
                        "/user/reset-by-token",
                        "/css/**", "/js/**", "/images/**"
                ).permitAll()
                // 公开查看他人主页（/user/profile/{id}）；「我的主页」/user/profile 仍需登录
                .requestMatchers(HttpMethod.GET, "/user/profile/*").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/user/profile/*").permitAll()
                // GET+HEAD：RSS 阅读器常先发 HEAD；仅放行 GET 会被 302 到登录
                .requestMatchers(HttpMethod.GET, "/notification/list").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/notification/list").permitAll()
                .requestMatchers(HttpMethod.GET, "/notification/detail/**").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/notification/detail/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/notification/rss/**").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/notification/rss/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/notification/export/pdf/**").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/notification/export/pdf/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/tournament/competition/match/detail/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/tournament/competition/knockout-bracket-data/**").permitAll()
                .requestMatchers("/user/manage/**").hasAnyRole("SUPER_ADMIN", "ADMIN")
                .requestMatchers("/user/registration-bans").hasAnyRole("SUPER_ADMIN", "ADMIN")
                .requestMatchers("/user/registration-ban/**").hasAnyRole("SUPER_ADMIN", "ADMIN")
                // anti-bot challenge/captcha：所有已登录用户可取票（守卫本身再约束写操作）
                .requestMatchers("/ops/anti-bot/**", "/admin/anti-bot/**").authenticated()
                // 总控台：对外用 /ops（远端 HTTPS 常拦 /admin）；/admin 仅本地/HTTP 兼容
                .requestMatchers("/ops/**", "/admin/**").hasAnyRole("SUPER_ADMIN", "ADMIN")
                .anyRequest().authenticated()
            )
            .formLogin(form -> form
                .loginPage("/user/login")
                .loginProcessingUrl("/login")
                .successHandler((request, response, authentication) -> {
                    // 检查用户是否需要修改密码
                    CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
                    User user = userDetails.getUser();
                    
                    System.out.println("DEBUG: User " + user.getUsername() + " passwordChanged: " + user.getPasswordChanged());
                    
                    // 如果密码未被修改过（passwordChanged为false），则跳转到修改密码页面
                    if (Boolean.TRUE.equals(user.getPasswordChanged())) {
                        System.out.println("DEBUG: Redirecting to change password page for user: " + user.getUsername());
                        response.sendRedirect("/user/change-password");
                    } else {
                        // 优先回到登录前想访问的地址（如个人主页），否则回首页
                        var saved = new org.springframework.security.web.savedrequest.HttpSessionRequestCache()
                                .getRequest(request, response);
                        String target = saved != null ? saved.getRedirectUrl() : null;
                        if (target != null && !target.isBlank()
                                && !target.contains("/user/login")
                                && !target.contains("/login")) {
                            System.out.println("DEBUG: Redirecting to saved request: " + target);
                            response.sendRedirect(target);
                        } else {
                            System.out.println("DEBUG: Redirecting to home page for user: " + user.getUsername());
                            response.sendRedirect("/");
                        }
                    }
                })
                .failureHandler((request, response, exception) -> {
                    System.out.println("DEBUG: Login failed for user. Exception: " + exception.getMessage());
                    response.sendRedirect("/user/login?error=true");
                })
                .permitAll()
            )
            .logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/user/login?logout=true")
                .permitAll()
            )
            .csrf(csrf -> csrf
                // Cookie 承载 CSRF；兼容「请求头带 Cookie 原值」与「表单带页面渲染 token」两种前端写法
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new SpaCsrfTokenRequestHandler())
            )
            // 允许同源页面在 iframe 中打开（赛事详情页弹窗内嵌 match 详情/录分）
            .headers(headers -> headers
                .frameOptions(frame -> frame.sameOrigin())
            );

        return http.build();
    }

    @Bean
    public WebSecurityCustomizer webSecurityCustomizer() {
        return web -> web.requestRejectedHandler((request, response, requestRejectedException) ->
                handleRejectedRequest(response, requestRejectedException));
    }

    private static void handleRejectedRequest(HttpServletResponse response, RequestRejectedException ex) {
        try {
            if (!response.isCommitted()) {
                response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Request rejected");
            }
        } catch (Exception ignored) {
            // 这里不再向外抛，避免污染日志
        }
    }

    /**
     * 浏览器 fetch：用 Cookie 中的原始 token 填 X-XSRF-TOKEN；
     * 传统表单：继续使用页面渲染出的 XOR token。
     */
    private static final class SpaCsrfTokenRequestHandler implements CsrfTokenRequestHandler {
        private final CsrfTokenRequestHandler plain = new CsrfTokenRequestAttributeHandler();
        private final CsrfTokenRequestHandler xor = new XorCsrfTokenRequestAttributeHandler();

        @Override
        public void handle(HttpServletRequest request, HttpServletResponse response,
                           Supplier<CsrfToken> csrfToken) {
            this.xor.handle(request, response, csrfToken);
            // 强制写出 Cookie，避免 Deferred CSRF 导致首屏 token 为空
            csrfToken.get();
        }

        @Override
        public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
            String headerValue = request.getHeader(csrfToken.getHeaderName());
            return (headerValue != null && !headerValue.isBlank())
                    ? this.plain.resolveCsrfTokenValue(request, csrfToken)
                    : this.xor.resolveCsrfTokenValue(request, csrfToken);
        }
    }
}
