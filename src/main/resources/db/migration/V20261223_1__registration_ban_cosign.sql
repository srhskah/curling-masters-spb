-- 禁止报名：普通管理员发起需超管+至少3名普通管理员会签后才生效；历史记录视为已生效
-- 幂等：列/表不存在才创建

SET @db := DATABASE();

-- effective
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'user_registration_ban' AND COLUMN_NAME = 'effective'
);
-- 默认 0：新插入若未显式写 effective，也不能误当成已生效；历史行在下方 UPDATE 中标为已生效
SET @sql := IF(@col_exists = 0,
  'ALTER TABLE user_registration_ban ADD COLUMN effective TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''是否已生效（会签完成或超管直禁）'' AFTER reason',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- effective_at
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'user_registration_ban' AND COLUMN_NAME = 'effective_at'
);
SET @sql := IF(@col_exists = 0,
  'ALTER TABLE user_registration_ban ADD COLUMN effective_at DATETIME NULL COMMENT ''生效时间'' AFTER effective',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- requires_cosign
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'user_registration_ban' AND COLUMN_NAME = 'requires_cosign'
);
SET @sql := IF(@col_exists = 0,
  'ALTER TABLE user_registration_ban ADD COLUMN requires_cosign TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''是否需会签（普通管理员发起）'' AFTER effective_at',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 历史数据：迁移前已有的禁止记录不受新会签规则影响，标为已生效且无需会签
-- 仅处理「尚未标记为需会签」的旧行，避免把待会签记录误打成已生效
UPDATE user_registration_ban
SET effective = 1,
    effective_at = COALESCE(effective_at, created_at),
    requires_cosign = 0
WHERE (requires_cosign IS NULL OR requires_cosign = 0)
  AND (effective IS NULL OR effective = 0)
  AND created_at < NOW();

CREATE TABLE IF NOT EXISTS user_registration_ban_acceptance (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    ban_id BIGINT NOT NULL COMMENT '禁止报名记录ID',
    user_id BIGINT NOT NULL COMMENT '签字人用户ID',
    signature MEDIUMTEXT NOT NULL COMMENT '电子签名（手写/文字绘入）',
    accepted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_ban_user (ban_id, user_id),
    INDEX idx_ban_id (ban_id),
    INDEX idx_user_id (user_id),
    CONSTRAINT fk_urb_acc_ban FOREIGN KEY (ban_id) REFERENCES user_registration_ban(id) ON DELETE CASCADE,
    CONSTRAINT fk_urb_acc_user FOREIGN KEY (user_id) REFERENCES `user`(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='禁止报名会签验收';
