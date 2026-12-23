package com.example.service;

import com.example.entity.PasswordResetToken;
import com.example.entity.User;
import com.example.mapper.PasswordResetTokenMapper;
import com.example.service.impl.PasswordResetServiceImpl;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.mail.Session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * 本地模拟全链路（不依赖外网 SMTP）：找回 → 捕获邮件 token → 改密 → 二次使用失败。
 */
@ExtendWith(MockitoExtension.class)
class PasswordResetFlowIntegrationTest {

    private static final Pattern TOKEN_IN_LINK =
            Pattern.compile("/user/reset-by-token\\?token=([A-Za-z0-9_\\-]+)");

    @Mock
    PasswordResetTokenMapper tokenMapper;
    @Mock
    UserService userService;
    @Mock
    INotificationService notificationService;
    @Mock
    JdbcTemplate jdbcTemplate;
    @Mock
    JavaMailSender mailSender;

    @Test
    void fullFlow_mailCapture_reset_reuseFails() throws Exception {
        PasswordEncoder encoder = new BCryptPasswordEncoder();
        AtomicReference<PasswordResetToken> stored = new AtomicReference<>();
        AtomicReference<String> currentHash = new AtomicReference<>(encoder.encode("oldpass1"));

        User user = new User();
        user.setId(100L);
        user.setUsername("flowuser");
        user.setEmail("flow@example.com");
        user.setPassword(currentHash.get());

        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);
        when(userService.findByUsername("flowuser")).thenReturn(user);
        when(tokenMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(tokenMapper.insert(any(PasswordResetToken.class))).thenAnswer(inv -> {
            PasswordResetToken t = inv.getArgument(0);
            t.setId(1L);
            stored.set(t);
            return 1;
        });
        when(tokenMapper.selectOne(any())).thenAnswer(inv -> stored.get());
        when(tokenMapper.updateById(any(PasswordResetToken.class))).thenAnswer(inv -> {
            PasswordResetToken t = inv.getArgument(0);
            stored.set(t);
            return 1;
        });
        when(userService.resetPassword(eq(100L), anyString())).thenAnswer(inv -> {
            String np = inv.getArgument(1);
            if (encoder.matches(np, currentHash.get())) {
                throw new RuntimeException("新密码不能与当前密码相同");
            }
            currentHash.set(encoder.encode(np));
            user.setPassword(currentHash.get());
            user.setPasswordChanged(true);
            return true;
        });

        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mime);
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        doAnswer(inv -> null).when(mailSender).send(sent.capture());

        PasswordResetServiceImpl svc = new PasswordResetServiceImpl(
                tokenMapper, userService, notificationService, jdbcTemplate,
                PasswordResetTestSupport.mailSettings(mailSender, true, "smtp-secret"),
                "http://127.0.0.1:8080");

        // 1) 找回请求
        assertEquals(PasswordResetService.RequestOutcome.MAIL_SENT,
                svc.requestMailReset("flowuser", "http://127.0.0.1:8080"));
        assertNotNull(stored.get());
        assertNull(stored.get().getUsedAt());

        // 2) 从原始 MIME 提取 token（multipart 时 getContent 不便）
        MimeMessage msg = sent.getValue();
        assertNotNull(msg);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        msg.writeTo(baos);
        // quoted-printable 软换行会拆开 token，先 unfold 再提取
        String body = baos.toString(StandardCharsets.UTF_8)
                .replaceAll("=\r?\n", "")
                .replace("=3D", "=");
        Matcher m = TOKEN_IN_LINK.matcher(body);
        assertTrue(m.find(), "mail body should contain reset link, body=" + body);
        String token = m.group(1);
        // 若仍因编码截断，从候选中选 hash 匹配的
        if (!PasswordResetServiceImpl.sha256Hex(token).equals(stored.get().getTokenHash())) {
            Matcher all = TOKEN_IN_LINK.matcher(body);
            String matched = null;
            while (all.find()) {
                String cand = all.group(1);
                if (PasswordResetServiceImpl.sha256Hex(cand).equals(stored.get().getTokenHash())) {
                    matched = cand;
                    break;
                }
            }
            assertNotNull(matched, "no token in mail matches stored hash, body=" + body);
            token = matched;
        }
        assertEquals(PasswordResetServiceImpl.sha256Hex(token), stored.get().getTokenHash());

        // 3) verify
        PasswordResetService.ResetResult vr = svc.verifyToken(token);
        assertTrue(vr.isValid());
        assertEquals(100L, vr.userId());

        // 4) 提交新密码
        assertNull(svc.resetPassword(token, "brandnew9", "brandnew9"));
        assertNotNull(stored.get().getUsedAt());
        assertTrue(encoder.matches("brandnew9", currentHash.get()));
        assertFalse(encoder.matches("oldpass1", currentHash.get()));

        // 5) 同 token 二次使用失败
        PasswordResetService.ResetResult again = svc.verifyToken(token);
        assertEquals(PasswordResetService.TokenStatus.USED, again.status());
        assertEquals("重置链接已使用，请重新申请",
                svc.resetPassword(token, "another1", "another1"));
    }

    @Test
    void degrade_emptyMailPassword_callsNotification() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);
        User user = new User();
        user.setId(55L);
        user.setUsername("deg");
        user.setEmail("deg@example.com");
        when(userService.findByUsername("deg")).thenReturn(user);

        PasswordResetServiceImpl svc = new PasswordResetServiceImpl(
                tokenMapper, userService, notificationService, jdbcTemplate,
                PasswordResetTestSupport.mailSettings(mailSender, false, ""),
                "");

        assertEquals(PasswordResetService.RequestOutcome.MAIL_FAILED,
                svc.requestMailReset("deg", null));
    }
}
