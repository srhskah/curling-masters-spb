package com.example.service;

import org.mockito.Mockito;
import org.springframework.mail.javamail.JavaMailSender;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

final class PasswordResetTestSupport {

    private PasswordResetTestSupport() {
    }

    static MailSettingsService mailSettings(JavaMailSender sender, boolean canSend, String password) {
        MailSettingsService mailSettings = Mockito.mock(MailSettingsService.class);
        MailSettingsService.RuntimeSettings settings = new MailSettingsService.RuntimeSettings(
                true,
                "127.0.0.1",
                1025,
                "noreply@test.local",
                password == null ? "" : password,
                "noreply@test.local",
                true,
                false,
                30,
                false
        );
        boolean ready = canSend && password != null && !password.isBlank();
        // setUp 里统一装配，部分用例不会走到发信路径
        lenient().when(mailSettings.canSend()).thenReturn(ready);
        lenient().when(mailSettings.resolve()).thenReturn(settings);
        lenient().when(mailSettings.createSender(any())).thenReturn(sender);
        return mailSettings;
    }
}
