-- 邮件重置密码一次性令牌（明文只出现在邮件；库内仅存 SHA-256）
SET @db := DATABASE();

CREATE TABLE IF NOT EXISTS `password_reset_token` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NOT NULL,
  `token_hash` VARCHAR(64) NOT NULL COMMENT 'SHA-256 hex of raw token',
  `email` VARCHAR(100) NOT NULL COMMENT '发送时邮箱快照',
  `expires_at` DATETIME NOT NULL,
  `used_at` DATETIME NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

SET @idx_user := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @db
      AND TABLE_NAME = 'password_reset_token'
      AND INDEX_NAME = 'idx_prt_user'
);
SET @sql_user := IF(@idx_user = 0,
    'CREATE INDEX `idx_prt_user` ON `password_reset_token` (`user_id`)',
    'SELECT 1');
PREPARE stmt_user FROM @sql_user;
EXECUTE stmt_user;
DEALLOCATE PREPARE stmt_user;

SET @idx_token := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @db
      AND TABLE_NAME = 'password_reset_token'
      AND INDEX_NAME = 'idx_prt_token'
);
SET @sql_token := IF(@idx_token = 0,
    'CREATE INDEX `idx_prt_token` ON `password_reset_token` (`token_hash`)',
    'SELECT 1');
PREPARE stmt_token FROM @sql_token;
EXECUTE stmt_token;
DEALLOCATE PREPARE stmt_token;

SET @idx_created := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @db
      AND TABLE_NAME = 'password_reset_token'
      AND INDEX_NAME = 'idx_prt_created'
);
SET @sql_created := IF(@idx_created = 0,
    'CREATE INDEX `idx_prt_created` ON `password_reset_token` (`created_at`)',
    'SELECT 1');
PREPARE stmt_created FROM @sql_created;
EXECUTE stmt_created;
DEALLOCATE PREPARE stmt_created;
