package com.example.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.entity.PasswordResetToken;
import com.example.entity.User;
import com.example.mapper.PasswordResetTokenMapper;
import com.example.service.impl.PasswordResetServiceImpl;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PasswordResetServiceTest {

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

    PasswordResetServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PasswordResetServiceImpl(
                tokenMapper,
                userService,
                notificationService,
                jdbcTemplate,
                PasswordResetTestSupport.mailSettings(mailSender, true, "secret-smtp-password"),
                "http://localhost:8080"
        );
    }

    @Test
    void sha256_isStableAndHexLength64() {
        String a = PasswordResetServiceImpl.sha256Hex("hello");
        String b = PasswordResetServiceImpl.sha256Hex("hello");
        assertEquals(a, b);
        assertEquals(64, a.length());
        assertNotEquals(a, PasswordResetServiceImpl.sha256Hex("world"));
    }

    @Test
    void generateRawToken_urlSafeAndLongEnough() {
        String t = PasswordResetServiceImpl.generateRawToken();
        assertNotNull(t);
        assertTrue(t.length() >= 32);
        assertFalse(t.contains("+"));
        assertFalse(t.contains("/"));
    }

    @Test
    void verifyToken_rejectsBlankExpiredUsed() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);

        assertEquals(PasswordResetService.TokenStatus.MISSING, service.verifyToken(null).status());
        assertEquals(PasswordResetService.TokenStatus.MISSING, service.verifyToken("  ").status());
        assertEquals(PasswordResetService.TokenStatus.INVALID, service.verifyToken("short").status());

        String raw = PasswordResetServiceImpl.generateRawToken();
        String hash = PasswordResetServiceImpl.sha256Hex(raw);

        PasswordResetToken expired = new PasswordResetToken();
        expired.setUserId(1L);
        expired.setTokenHash(hash);
        expired.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(tokenMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(expired);
        assertEquals(PasswordResetService.TokenStatus.EXPIRED, service.verifyToken(raw).status());

        PasswordResetToken used = new PasswordResetToken();
        used.setUserId(1L);
        used.setTokenHash(hash);
        used.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        used.setUsedAt(LocalDateTime.now());
        when(tokenMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(used);
        assertEquals(PasswordResetService.TokenStatus.USED, service.verifyToken(raw).status());
    }

    @Test
    void resetPassword_rejectsWeakAndMismatch() {
        assertEquals("密码至少 6 位", service.resetPassword("x".repeat(40), "123", "123"));
        assertEquals("两次输入的密码不一致",
                service.resetPassword("x".repeat(40), "123456", "654321"));
    }

    @Test
    void requestReset_sendsMailWithLinkContainingToken() throws Exception {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);

        User user = new User();
        user.setId(42L);
        user.setUsername("alice");
        user.setEmail("alice@example.com");
        when(userService.findByUsername("alice")).thenReturn(user);
        when(tokenMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
        when(tokenMapper.insert(any(PasswordResetToken.class))).thenReturn(1);

        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mime);

        ArgumentCaptor<PasswordResetToken> tokenCap = ArgumentCaptor.forClass(PasswordResetToken.class);

        PasswordResetService.RequestOutcome outcome =
                service.requestMailReset("alice", "http://localhost:8080");
        assertEquals(PasswordResetService.RequestOutcome.MAIL_SENT, outcome);

        verify(tokenMapper).insert(tokenCap.capture());
        verify(mailSender).send(any(MimeMessage.class));
        verify(notificationService, never()).sendForgotPasswordNotification(any());

        PasswordResetToken stored = tokenCap.getValue();
        assertEquals(42L, stored.getUserId());
        assertEquals("alice@example.com", stored.getEmail());
        assertNotNull(stored.getTokenHash());
        assertEquals(64, stored.getTokenHash().length());
        assertTrue(stored.getExpiresAt().isAfter(LocalDateTime.now()));
    }

    @Test
    void requestMailReset_failsWhenMailPasswordBlank() {
        PasswordResetServiceImpl noMail = new PasswordResetServiceImpl(
                tokenMapper, userService, notificationService, jdbcTemplate,
                PasswordResetTestSupport.mailSettings(mailSender, false, ""),
                "http://localhost:8080");

        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);
        User user = new User();
        user.setId(7L);
        user.setUsername("bob");
        user.setEmail("bob@example.com");
        when(userService.findByUsername("bob")).thenReturn(user);

        assertEquals(PasswordResetService.RequestOutcome.MAIL_FAILED,
                noMail.requestMailReset("bob", null));
        verify(notificationService, never()).sendForgotPasswordNotification(any());
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void requestMailReset_failsWhenTableMissing() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(0);
        User user = new User();
        user.setId(9L);
        user.setUsername("carol");
        user.setEmail("carol@example.com");
        when(userService.findByUsername("carol")).thenReturn(user);

        assertEquals(PasswordResetService.RequestOutcome.MAIL_FAILED,
                service.requestMailReset("carol", null));
        verify(notificationService, never()).sendForgotPasswordNotification(any());
    }

    @Test
    void requestAdminHelp_notifiesAdmins() {
        User user = new User();
        user.setId(8L);
        user.setUsername("admin-help");
        user.setEmail("ah@example.com");
        when(userService.findByUsername("admin-help")).thenReturn(user);

        assertEquals(PasswordResetService.RequestOutcome.ADMIN_NOTIFIED,
                service.requestAdminHelp("admin-help"));
        verify(notificationService).sendForgotPasswordNotification(8L);
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void requestReset_unknownAccount_doesNotLeakOrNotify() {
        when(userService.findByUsername("ghost")).thenReturn(null);
        // findByEmail 走 lambdaQuery；mock 抛错时服务应吞掉并视为不存在
        when(userService.lambdaQuery()).thenThrow(new RuntimeException("no chain in unit test"));

        assertEquals(PasswordResetService.RequestOutcome.MAIL_SENT,
                service.requestMailReset("ghost", null));
        verify(notificationService, never()).sendForgotPasswordNotification(any());
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void resetPassword_successMarksUsed() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);
        String raw = PasswordResetServiceImpl.generateRawToken();
        String hash = PasswordResetServiceImpl.sha256Hex(raw);

        PasswordResetToken row = new PasswordResetToken();
        row.setId(1L);
        row.setUserId(3L);
        row.setTokenHash(hash);
        row.setExpiresAt(LocalDateTime.now().plusMinutes(20));
        when(tokenMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(row);
        when(userService.resetPassword(3L, "newpass1")).thenReturn(true);
        when(tokenMapper.updateById(any(PasswordResetToken.class))).thenReturn(1);

        assertNull(service.resetPassword(raw, "newpass1", "newpass1"));
        assertNotNull(row.getUsedAt());
        verify(tokenMapper, atLeastOnce()).updateById(row);
    }

    @Test
    void requestReset_fallsBackWhenSendThrows() throws Exception {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq("password_reset_token")))
                .thenReturn(1);
        User user = new User();
        user.setId(11L);
        user.setUsername("dave");
        user.setEmail("dave@example.com");
        when(userService.findByUsername("dave")).thenReturn(user);
        when(tokenMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
        when(tokenMapper.insert(any(PasswordResetToken.class))).thenReturn(1);
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        doThrow(new RuntimeException("smtp down")).when(mailSender).send(any(MimeMessage.class));

        assertEquals(PasswordResetService.RequestOutcome.MAIL_FAILED,
                service.requestMailReset("dave", "http://localhost:8080"));
        verify(notificationService, never()).sendForgotPasswordNotification(any());
    }
}
