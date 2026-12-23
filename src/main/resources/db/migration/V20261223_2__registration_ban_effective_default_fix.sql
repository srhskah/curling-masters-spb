-- 修复：effective 默认 1 会导致插入未带 false 时「未会签却已生效」
-- 1) 新行默认未生效；2) 需会签但签字未齐的记录强制改回未生效

SET @db := DATABASE();

-- 将默认值改为 0（列已存在时）
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'user_registration_ban' AND COLUMN_NAME = 'effective'
);
SET @sql := IF(@col_exists > 0,
  'ALTER TABLE user_registration_ban MODIFY COLUMN effective TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''是否已生效（会签完成或超管直禁）''',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 会签未齐却已生效：改回未生效（含 requires_cosign 被 DEFAULT 0 吃掉、但已有会签行的误生效记录）
SET @acc_exists := (
  SELECT COUNT(*) FROM information_schema.TABLES
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'user_registration_ban_acceptance'
);

SET @sql := IF(@acc_exists > 0 AND @col_exists > 0,
  'UPDATE user_registration_ban urb
   INNER JOIN `user` creator ON creator.id = urb.created_by AND creator.role = 1
   SET urb.effective = 0,
       urb.effective_at = NULL,
       urb.requires_cosign = 1
   WHERE urb.effective = 1
     AND EXISTS (
       SELECT 1 FROM user_registration_ban_acceptance a WHERE a.ban_id = urb.id
     )
     AND NOT (
       (SELECT COUNT(DISTINCT a.user_id)
          FROM user_registration_ban_acceptance a
          INNER JOIN `user` u ON u.id = a.user_id
         WHERE a.ban_id = urb.id AND u.role = 0) >= 1
       AND
       (SELECT COUNT(DISTINCT a.user_id)
          FROM user_registration_ban_acceptance a
          INNER JOIN `user` u ON u.id = a.user_id
         WHERE a.ban_id = urb.id AND u.role = 1) >= 3
     )',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 标记为需会签、但签字未齐却已生效的记录（无创建人角色限制）
SET @sql := IF(@acc_exists > 0 AND @col_exists > 0,
  'UPDATE user_registration_ban urb
   SET urb.effective = 0, urb.effective_at = NULL
   WHERE urb.requires_cosign = 1
     AND urb.effective = 1
     AND NOT (
       (SELECT COUNT(DISTINCT a.user_id)
          FROM user_registration_ban_acceptance a
          INNER JOIN `user` u ON u.id = a.user_id
         WHERE a.ban_id = urb.id AND u.role = 0) >= 1
       AND
       (SELECT COUNT(DISTINCT a.user_id)
          FROM user_registration_ban_acceptance a
          INNER JOIN `user` u ON u.id = a.user_id
         WHERE a.ban_id = urb.id AND u.role = 1) >= 3
     )',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
