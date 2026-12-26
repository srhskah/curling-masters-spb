package com.example.security.antibot;

/**
 * 高危管理操作分类（需 X-Action-Password 二次认证）。
 */
public enum HighRiskAdminAction {
    BATCH_CREATE_USERS,
    DELETE_USER,
    ELEVATE_OR_EDIT_ROLE,
    RESET_USER_PASSWORD,
    DELETE_NOTIFICATION,
    /** 总控台一键导入数据库 */
    DB_IMPORT
}
