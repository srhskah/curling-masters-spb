package com.example.service;

import com.example.service.impl.MailSettingsServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MailSettingsServiceTest {

    @Mock
    SystemConfigService systemConfigService;

    MailSettingsServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new MailSettingsServiceImpl(
                systemConfigService,
                true,
                "env-host.example",
                587,
                "env@example.com",
                "env-secret",
                "env@example.com",
                true,
                false,
                30
        );
    }

    @Test
    void resolve_fallsBackToEnvWhenNotBound() {
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_BOUND), isNull()))
                .thenReturn(null);
        MailSettingsService.RuntimeSettings s = service.resolve();
        assertFalse(s.bound());
        assertEquals("env-host.example", s.host());
        assertEquals("env-secret", s.password());
        assertTrue(service.canSend());
    }

    @Test
    void save_persistsBoundConfigAndKeepsPasswordWhenBlank() {
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_BOUND), isNull()))
                .thenReturn("true");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_PASSWORD), isNull()))
                .thenReturn("kept-secret");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_HOST), isNull()))
                .thenReturn("old.example");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_PORT), isNull()))
                .thenReturn("587");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_USERNAME), isNull()))
                .thenReturn("u@x.com");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_FROM), isNull()))
                .thenReturn("u@x.com");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_ENABLED), isNull()))
                .thenReturn("true");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_STARTTLS), isNull()))
                .thenReturn("true");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_STARTTLS_REQUIRED), isNull()))
                .thenReturn("false");
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_TTL), isNull()))
                .thenReturn("30");

        Map<String, Object> body = new HashMap<>();
        body.put("enabled", true);
        body.put("host", "new.example");
        body.put("port", 465);
        body.put("username", "new@example.com");
        body.put("from", "new@example.com");
        body.put("password", "");
        body.put("starttls", false);
        body.put("starttlsRequired", false);
        body.put("ttlMinutes", 45);

        service.save(body);

        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> valCap = ArgumentCaptor.forClass(String.class);
        verify(systemConfigService, atLeastOnce())
                .setConfigValue(keyCap.capture(), valCap.capture(), anyString());
        assertTrue(keyCap.getAllValues().contains(MailSettingsServiceImpl.KEY_HOST));
        assertTrue(valCap.getAllValues().contains("new.example"));
        assertTrue(valCap.getAllValues().contains("kept-secret"));
        assertTrue(valCap.getAllValues().contains("45"));
    }

    @Test
    void save_rejectsMissingHost() {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "a@b.com");
        body.put("password", "x");
        assertThrows(IllegalArgumentException.class, () -> service.save(body));
    }

    @Test
    void createSender_usesSslOn465() {
        MailSettingsService.RuntimeSettings settings = new MailSettingsService.RuntimeSettings(
                true, "smtp.example", 465, "u", "p", "u", false, false, 30, true);
        JavaMailSenderImpl sender = (JavaMailSenderImpl) service.createSender(settings);
        assertEquals(465, sender.getPort());
        assertEquals("true", sender.getJavaMailProperties().getProperty("mail.smtp.ssl.enable"));
    }

    @Test
    void getView_neverExposesPassword() {
        when(systemConfigService.getConfigValue(eq(MailSettingsServiceImpl.KEY_BOUND), isNull()))
                .thenReturn(null);
        Map<String, Object> view = service.getView();
        assertFalse(view.containsKey("password"));
        assertTrue(Boolean.TRUE.equals(view.get("passwordConfigured")));
        assertEquals("environment", view.get("source"));
    }
}
