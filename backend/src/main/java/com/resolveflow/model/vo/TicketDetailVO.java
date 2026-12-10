package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

/** 工单完整详情视图对象，包含可见评论与状态流转审计轨迹。 */
@Getter
@Builder
public class TicketDetailVO {

    private final Long id;
    private final Long tenantId;
    private final String ticketNo;
    private final String title;
    private final String description;
    private final String errorLog;
    private final Long creatorId;
    private final String creatorName;
    private final Long assigneeId;
    private final String assigneeName;
    private final Long skillGroupId;
    private final String skillGroupName;
    private final String status;
    private final String priority;
    private final String triagePayload;
    private final OffsetDateTime slaResponseDue;
    private final OffsetDateTime slaResolveDue;
    private final OffsetDateTime firstResponseTime;
    private final OffsetDateTime resolvedTime;
    private final OffsetDateTime closedTime;
    private final Integer satisfactionScore;
    private final String satisfactionComment;
    private final OffsetDateTime ratedTime;
    private final Boolean slaEscalated;
    private final Integer version;
    private final OffsetDateTime createTime;
    private final OffsetDateTime updateTime;
    private final List<TicketCommentVO> comments;
    private final List<TicketEventLogVO> eventLogs;
}
