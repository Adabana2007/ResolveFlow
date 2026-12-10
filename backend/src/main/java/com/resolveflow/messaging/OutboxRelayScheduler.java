package com.resolveflow.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.mapper.OutboxEventMapper;
import com.resolveflow.model.dto.OutboxKbPublishMessageDTO;
import com.resolveflow.model.dto.OutboxTicketMessageDTO;
import com.resolveflow.model.entity.OutboxEventDO;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Outbox 本地消息中继调度器，严格校验 Publisher Confirm 与 Mandatory Return 后才置 SENT。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelayScheduler {

    private static final long CONFIRM_TIMEOUT_SECONDS = 5L;

    private final OutboxEventMapper outboxEventMapper;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final ResolveFlowProperties properties;

    /** 扫描到期未投递的 Outbox 事件并可靠投递到 RabbitMQ，返回本批成功投递条数。 */
    @Scheduled(fixedDelayString = "${resolveflow.outbox.relay-fixed-delay-ms:2000}")
    public int relayPendingEvents() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<OutboxEventDO> events = outboxEventMapper.listDuePendingEvents(now, properties.getOutbox().getBatchSize());
        if (events == null || events.isEmpty()) {
            return 0;
        }

        int sentCount = 0;
        for (OutboxEventDO event : events) {
            if (relaySingleEvent(event)) {
                sentCount++;
            }
        }
        return sentCount;
    }

    private boolean relaySingleEvent(OutboxEventDO event) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        try {
            Object message = deserializeOutboxPayload(event);
            CorrelationData correlationData = new CorrelationData(event.getEventId());

            rabbitTemplate.convertAndSend(
                    RabbitMqConstants.TICKET_EVENTS_EXCHANGE,
                    event.getRoutingKey(),
                    message,
                    msg -> {
                        msg.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                        msg.getMessageProperties().setMessageId(event.getEventId());
                        if (event.getTraceId() != null) {
                            msg.getMessageProperties().setHeader("traceId", event.getTraceId());
                        }
                        return msg;
                    },
                    correlationData);

            // 必须同时校验 Broker Confirm Ack 且未触发 Mandatory Return：防止交换机路由丢失造成静默丢消息。
            CorrelationData.Confirm confirm = correlationData.getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            boolean acked = confirm != null && confirm.isAck();
            boolean unroutableReturned = correlationData.getReturned() != null;

            if (acked && !unroutableReturned) {
                outboxEventMapper.markSent(event.getId(), OffsetDateTime.now(ZoneOffset.UTC));
                return true;
            }

            String reason = unroutableReturned
                    ? "Unroutable message returned by broker: " + correlationData.getReturned().getReplyText()
                    : "Broker NACK: " + (confirm != null ? confirm.getReason() : "null confirm");
            scheduleRetryOrFail(event, reason, now);
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            scheduleRetryOrFail(event, "Interrupted waiting for broker confirm", now);
            return false;
        } catch (Exception ex) {
            log.warn("Outbox relay failed for eventId={}: {}", event.getEventId(), ex.getMessage());
            scheduleRetryOrFail(event, ex.getMessage(), now);
            return false;
        }
    }

    private void scheduleRetryOrFail(OutboxEventDO event, String errorMessage, OffsetDateTime now) {
        int nextRetryCount = (event.getRetryCount() == null ? 0 : event.getRetryCount()) + 1;
        int maxRetries = properties.getOutbox().getMaxRetryCount();
        String nextStatus = nextRetryCount >= maxRetries ? "FAILED" : "PENDING";
        long backoffSeconds = Math.min(60L, 1L << Math.min(nextRetryCount, 6));
        outboxEventMapper.markRetryOrFailed(
                event.getId(),
                nextStatus,
                nextRetryCount,
                now.plusSeconds(backoffSeconds),
                errorMessage,
                now);
    }

    private Object deserializeOutboxPayload(OutboxEventDO event) throws Exception {
        if ("KB_ARTICLE".equals(event.getAggregateType())) {
            return objectMapper.readValue(event.getPayload(), OutboxKbPublishMessageDTO.class);
        }
        return objectMapper.readValue(event.getPayload(), OutboxTicketMessageDTO.class);
    }
}
