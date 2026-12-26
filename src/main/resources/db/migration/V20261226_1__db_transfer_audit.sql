-- 总控台数据库一键导入/导出操作留痕（导入须电子签名）

CREATE TABLE IF NOT EXISTS db_transfer_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    operator_user_id BIGINT NOT NULL COMMENT '操作人用户ID',
    operator_username VARCHAR(128) NULL COMMENT '操作人用户名',
    operator_role INT NULL COMMENT '操作人角色 0/1/2',
    direction VARCHAR(16) NOT NULL COMMENT 'EXPORT / IMPORT',
    mode_code VARCHAR(32) NOT NULL COMMENT 'SCHEMA/DATA/FULL 或 DATA_INSERT_ONLY/DATA_OVERWRITE/FULL_REPLACE',
    filename VARCHAR(255) NULL COMMENT '导出/导入文件名',
    file_size BIGINT NULL COMMENT '字节数',
    file_sha256 CHAR(64) NULL COMMENT '文件内容 SHA-256',
    signature MEDIUMTEXT NULL COMMENT '导入时电子签名（导出可空）',
    status VARCHAR(16) NOT NULL COMMENT 'SUCCESS / FAILED',
    message VARCHAR(1000) NULL COMMENT '结果摘要',
    detail_json MEDIUMTEXT NULL COMMENT '附加详情 JSON',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_db_transfer_created (created_at),
    INDEX idx_db_transfer_operator (operator_user_id),
    INDEX idx_db_transfer_direction (direction)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据库导入导出审计';
