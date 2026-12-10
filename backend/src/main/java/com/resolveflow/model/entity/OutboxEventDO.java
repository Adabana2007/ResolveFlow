package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.resolveflow.common.mybatis.PgJsonbTypeHandler;
import java.time.OffsetDateTime;
import lombok.Data;

/** Outbox 本地消息表数据对象，映射 outbox_event 表。 */
@Data
@TableName(value = "outbox_event", autoResultMap = true)
public class OutboxEventDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;
    private Long tenantId;
    private String aggregateType;
    private Long aggregateId;
    private String eventType;
    private String routingKey;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private String payload;

    private String traceId;
    /** 投递状态：PENDING / SENT / FAILED。 */
    private String status;
    private Integer retryCount;
    private OffsetDateTime nextRetryTime;
    private String lastError;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
