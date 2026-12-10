package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.resolveflow.common.mybatis.PgJsonbTypeHandler;
import java.time.OffsetDateTime;
import lombok.Data;

/** 工单状态流转与操作审计日志数据对象，映射只追加表 ticket_event_log。 */
@Data
@TableName(value = "ticket_event_log", autoResultMap = true)
public class TicketEventLogDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private Long ticketId;
    private String eventType;
    private String fromStatus;
    private String toStatus;
    private Long operatorId;
    /** 触发源类型：USER / SYSTEM / AI。 */
    private String operatorType;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private String detailPayload;

    private String traceId;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
