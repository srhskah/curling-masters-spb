package com.example.service;

import org.springframework.mail.javamail.JavaMailSender;

import java.util.Map;

/**
 * 邮件服务器运行时配置：总控台绑定/换绑优先，否则回退环境变量 / application.properties。
 */
public interface MailSettingsService {

    /** 总控台展示（不含明文密码） */
    Map<String, Object> getView();

    /**
     * 保存绑定。password 为空字符串或 null 时保留原密码（换绑其它字段时不必重填）。
     */
    void save(Map<String, Object> body);

    /** 清除数据库绑定，回退到环境变量默认 */
    void clearBinding();

    /** 当前是否具备发信条件（已启用且 host/user/password 齐全） */
    boolean canSend();

    /** 解析当前生效配置（含密码，仅服务端内部用） */
    RuntimeSettings resolve();

    /** 按当前生效配置构建 sender（每次新建，便于换绑后立即生效） */
    JavaMailSender createSender(RuntimeSettings settings);

    /**
     * 向指定邮箱发一封测试信。
     *
     * @return null 表示成功；非空为错误文案
     */
    String sendTest(String toEmail);

    record RuntimeSettings(
            boolean enabled,
            String host,
            int port,
            String username,
            String password,
            String from,
            boolean starttls,
            boolean starttlsRequired,
            int ttlMinutes,
            boolean bound
    ) {
        public boolean hasCredentials() {
            return host != null && !host.isBlank()
                    && username != null && !username.isBlank()
                    && password != null && !password.isBlank();
        }
    }
}
