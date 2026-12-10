package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 经 Outbox 与 RabbitMQ 流转的工单领域事件消息体。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class OutboxTicketMessageDTO {

    private String eventId;
    private Long tenantId;
    private Long ticketId;
    private String ticketNo;
    private String eventType;
    private String traceId;
}
