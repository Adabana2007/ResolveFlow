package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;

/** 工单审计事件日志视图对象。 */
@Getter
@Builder
public class TicketEventLogVO {

    private final Long id;
    private final String eventType;
    private final String fromStatus;
    private final String toStatus;
    private final Long operatorId;
    private final String operatorType;
    private final String detailPayload;
    private final String traceId;
    private final OffsetDateTime createTime;
}
