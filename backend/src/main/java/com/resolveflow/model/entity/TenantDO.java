package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Data;

/** 租户表数据对象，映射 tenant 表。 */
@Data
@TableName("tenant")
public class TenantDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantCode;
    private String tenantName;
    /** 每日允许消耗的 AI Token 上限。 */
    private Integer dailyTokenQuota;
    /** 租户状态：ACTIVE / SUSPENDED。 */
    private String status;

    @TableLogic
    @TableField("is_deleted")
    private Boolean deleted;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
