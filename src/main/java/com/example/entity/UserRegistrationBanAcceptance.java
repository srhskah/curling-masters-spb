package com.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("user_registration_ban_acceptance")
public class UserRegistrationBanAcceptance {
    @TableId(type = IdType.AUTO)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    @TableField("ban_id")
    @JsonSerialize(using = ToStringSerializer.class)
    private Long banId;

    @TableField("user_id")
    @JsonSerialize(using = ToStringSerializer.class)
    private Long userId;

    /** 签字人用户名（查询填充，不落库） */
    @TableField(exist = false)
    private String username;

    /** 签字人角色（查询填充） */
    @TableField(exist = false)
    private Integer role;

    private String signature;

    @TableField("accepted_at")
    private LocalDateTime acceptedAt;
}
