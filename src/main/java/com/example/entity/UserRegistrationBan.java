package com.example.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户禁止报名记录
 */
@Getter
@Setter
@TableName("user_registration_ban")
public class UserRegistrationBan {
    @TableId(type = IdType.AUTO)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    @TableField("user_id")
    @JsonSerialize(using = ToStringSerializer.class)
    private Long userId;

    /** 被禁止报名的用户名（查询时填充，不落库） */
    @TableField(exist = false)
    private String username;

    /** 禁止报名类型 */
    private String banType;

    /** 目标赛事等级代码 */
    @TableField("target_level_code")
    private String targetLevelCode;

    /** 目标赛季ID */
    @TableField("target_season_id")
    private Long targetSeasonId;

    /** 目标年份 */
    @TableField("target_year")
    private Integer targetYear;

    /** 禁止数量（届次/系列数） */
    private Integer banCount;

    /** 是否禁止赛季总决赛/年终总决赛 */
    @TableField("ban_final_tournament")
    private Boolean banFinalTournament;

    /** 禁止理由 */
    private String reason;

    /**
     * 是否已生效。超管直禁立即 true；普通管理员发起需会签凑齐后才 true。
     * 缺列（仅 restore 旧库）时业务侧按 true 处理。
     * ALWAYS：必须写入 false，避免列 DEFAULT 1 导致“未会签却已生效”。
     */
    @TableField(insertStrategy = FieldStrategy.ALWAYS, updateStrategy = FieldStrategy.ALWAYS)
    private Boolean effective;

    @TableField(value = "effective_at", insertStrategy = FieldStrategy.ALWAYS, updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime effectiveAt;

    /** 是否需要会签（普通管理员发起） */
    @TableField(value = "requires_cosign", insertStrategy = FieldStrategy.ALWAYS, updateStrategy = FieldStrategy.ALWAYS)
    private Boolean requiresCosign;

    /** 操作管理员ID */
    @TableField("created_by")
    @JsonSerialize(using = ToStringSerializer.class)
    private Long createdBy;

    /** 操作管理员用户名（查询时填充，不落库） */
    @TableField(exist = false)
    private String createdByUsername;

    /** 关联的消息通知ID */
    @TableField("notification_message_id")
    private Long notificationMessageId;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    /** 会签列表（查询填充，不落库） */
    @TableField(exist = false)
    private List<UserRegistrationBanAcceptance> acceptances = new ArrayList<>();

    /** 会签进度文案（查询填充） */
    @TableField(exist = false)
    private String cosignProgress;
}