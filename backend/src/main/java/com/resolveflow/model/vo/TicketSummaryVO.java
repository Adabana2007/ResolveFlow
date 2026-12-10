package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;

/** 工单大厅列表项视图对象。 */
@Getter
@Builder
public class TicketSummaryVO {

    private final Long id;
    private final String ticketNo;
    private final String title;
    private final String status;
    private final String priority;
    private final Long creatorId;
    private final String creatorName;
    private final Long assigneeId;
    private final String assigneeName;
    private final Long skillGroupId;
    private final String skillGroupName;
    private final OffsetDateTime slaResponseDue;
    private final OffsetDateTime slaResolveDue;
    private final Boolean slaEscalated;
    private final Integer version;
    private final OffsetDateTime createTime;
    private final OffsetDateTime updateTime;
}
