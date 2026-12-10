package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;

/** 高危动作 HITL 审批单视图对象。 */
@Getter
@Builder
public class ApprovalTicketVO {

    private final Long id;
    private final Long ticketId;
    private final String ticketNo;
    private final String ticketTitle;
    private final String actionType;
    private final String actionPayload;
    private final String langgraphThreadId;
    private final String status;
    private final Long requesterId;
    private final String requesterName;
    private final Long approverId;
    private final String approverName;
    private final String decisionComment;
    private final OffsetDateTime decidedTime;
    private final Integer version;
    private final OffsetDateTime createTime;
}
