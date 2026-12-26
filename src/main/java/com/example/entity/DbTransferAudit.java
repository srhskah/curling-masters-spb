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
@TableName("db_transfer_audit")
public class DbTransferAudit {
    @TableId(type = IdType.AUTO)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    @TableField("operator_user_id")
    @JsonSerialize(using = ToStringSerializer.class)
    private Long operatorUserId;

    @TableField("operator_username")
    private String operatorUsername;

    @TableField("operator_role")
    private Integer operatorRole;

    /** EXPORT / IMPORT */
    private String direction;

    @TableField("mode_code")
    private String modeCode;

    private String filename;

    @TableField("file_size")
    private Long fileSize;

    @TableField("file_sha256")
    private String fileSha256;

    private String signature;

    /** SUCCESS / FAILED */
    private String status;

    private String message;

    @TableField("detail_json")
    private String detailJson;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
