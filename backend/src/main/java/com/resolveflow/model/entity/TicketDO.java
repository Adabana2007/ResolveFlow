package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.resolveflow.common.mybatis.PgJsonbTypeHandler;
import java.time.OffsetDateTime;
import lombok.Data;

/** 工单主表数据对象，映射 ticket 表。 */
@Data
@TableName(value = "ticket", autoResultMap = true)
public class TicketDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String ticketNo;
    private String title;
    private String description;
    private String errorLog;
    private Long creatorId;
    private Long assigneeId;
    private Long skillGroupId;
    /** 工单状态机编码，取值范围见 TicketStatusEnum。 */
    private String status;
    /** 优先级编码：P0 / P1 / P2 / P3。 */
    private String priority;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private String triagePayload;

    private OffsetDateTime slaResponseDue;
    private OffsetDateTime slaResolveDue;
    private OffsetDateTime firstResponseTime;
    private OffsetDateTime resolvedTime;
    private OffsetDateTime closedTime;

    /** 客户结单满意度评分（1-5 星）。 */
    private Integer satisfactionScore;
    private String satisfactionComment;
    private OffsetDateTime ratedTime;

    /** 是否已触发过 SLA 超时自动升级，防止定时扫描重复升级。 */
    @TableField("is_sla_escalated")
    private Boolean slaEscalated;

    /** 并发抢单与状态变更乐观锁版本号。 */
    @Version
    private Integer version;

    @TableLogic
    @TableField("is_deleted")
    private Boolean deleted;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
