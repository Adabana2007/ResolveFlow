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

/** AI 高危动作 HITL 审批单数据对象，映射 approval_ticket 表。 */
@Data
@TableName(value = "approval_ticket", autoResultMap = true)
public class ApprovalTicketDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private Long ticketId;
    /** 高危动作类型：ESCALATE_P0 / COMPENSATION / BATCH_CLOSE。 */
    private String actionType;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private String actionPayload;

    /** LangGraph interrupt() 挂起的线程唯一标识。 */
    private String langgraphThreadId;
    /** 审批状态：PENDING / APPROVED / REJECTED / CANCELLED。 */
    private String status;
    private Long requesterId;
    private Long approverId;
    private String decisionComment;
    private OffsetDateTime decidedTime;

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
