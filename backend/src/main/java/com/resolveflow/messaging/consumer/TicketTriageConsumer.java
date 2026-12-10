package com.resolveflow.messaging.consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.domain.enums.TicketPriorityEnum;
import com.resolveflow.domain.enums.TicketStatusEnum;
import com.resolveflow.domain.sla.SlaPolicyCalculator;
import com.resolveflow.manager.AiGatewayManager;
import com.resolveflow.manager.OutboxManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.dto.AiTriageRequestDTO;
import com.resolveflow.model.dto.AiTriageResponseDTO;
import com.resolveflow.model.dto.OutboxTicketMessageDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 进单分诊异步消费者：在数据库事务外调用 Python 分诊，在短事务内幂等落库并在 AI 宕机时降级人工池。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TicketTriageConsumer {

    private final OutboxManager outboxManager;
    private final AiGatewayManager aiGatewayManager;
    private final TicketMapper ticketMapper;
    private final SkillGroupMapper skillGroupMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ResolveFlowProperties properties;

    @RabbitListener(queues = RabbitMqConstants.QUEUE_TICKET_TRIAGE)
    public void onTicketCreated(OutboxTicketMessageDTO payload, Message rawMessage, Channel channel) throws IOException {
        long deliveryTag = rawMessage.getMessageProperties().getDeliveryTag();
        if (payload == null || payload.getEventId() == null || payload.getTicketId() == null) {
            // 畸形毒丸消息不重回队列：直接 NACK 路由到 DLQ 隔离，避免堵塞正常工单分诊。
            log.error("Malformed triage message routed to DLQ: payload={}", payload);
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        try {
            processIdempotently(payload);
            channel.basicAck(deliveryTag, false);
        } catch (Exception ex) {
            log.error("Ticket triage consumer failed, routing to DLQ: eventId={}, ticketId={}",
                    payload.getEventId(), payload.getTicketId(), ex);
            channel.basicNack(deliveryTag, false, false);
        }
    }

    /** 事务外执行远程 AI 调用，短事务内完成幂等占位、工单回写与 ai_call_log 成本落账。 */
    public void processIdempotently(OutboxTicketMessageDTO payload) {
        TicketDO ticket = ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getId,
                        TicketDO::getTenantId,
                        TicketDO::getTicketNo,
                        TicketDO::getTitle,
                        TicketDO::getDescription,
                        TicketDO::getErrorLog,
                        TicketDO::getStatus,
                        TicketDO::getPriority,
                        TicketDO::getSkillGroupId,
                        TicketDO::getCreateTime)
                .eq(TicketDO::getId, payload.getTicketId())
                .eq(TicketDO::getTenantId, payload.getTenantId()));
        if (ticket == null) {
            log.warn("Ticket not found during triage consumption: ticketId={}", payload.getTicketId());
            return;
        }

        List<SkillGroupDO> activeGroups = skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId, SkillGroupDO::getGroupCode)
                .eq(SkillGroupDO::getTenantId, payload.getTenantId())
                .eq(SkillGroupDO::getStatus, "ACTIVE"));
        Map<String, Long> groupIdByCode = activeGroups == null
                ? Map.of()
                : activeGroups.stream().collect(Collectors.toMap(
                        SkillGroupDO::getGroupCode, SkillGroupDO::getId, (a, b) -> a));

        // 严禁在 @Transactional 数据库事务内调用远程 AI 接口：避免 LLM 秒级延迟占满 HikariCP 连接池。
        AiGatewayManager.TriageCallOutcome outcome = invokeAiIfEnabled(ticket, groupIdByCode, payload.getTraceId());

        transactionTemplate.executeWithoutResult(status ->
                applyOutcomeIdempotentlyInTx(payload, ticket, groupIdByCode, outcome));
    }

    private AiGatewayManager.TriageCallOutcome invokeAiIfEnabled(
            TicketDO ticket,
            Map<String, Long> groupIdByCode,
            String inheritedTraceId) {
        if (!properties.getAi().isTriageEnabled() || groupIdByCode.isEmpty()) {
            String fallbackTraceId = inheritedTraceId != null && !inheritedTraceId.isBlank()
                    ? inheritedTraceId
                    : UUID.randomUUID().toString().replace("-", "");
            return AiGatewayManager.TriageCallOutcome.degraded("AI_TRIAGE_DISABLED", fallbackTraceId, 0);
        }

        AiTriageRequestDTO req = AiTriageRequestDTO.builder()
                .tenantId(String.valueOf(ticket.getTenantId()))
                .ticketId(ticket.getId())
                .ticketNo(ticket.getTicketNo())
                .title(ticket.getTitle())
                .description(ticket.getDescription())
                .errorLog(ticket.getErrorLog())
                .availableSkillGroups(List.copyOf(groupIdByCode.keySet()))
                .build();
        return aiGatewayManager.callTriage(req, inheritedTraceId);
    }

    private void applyOutcomeIdempotentlyInTx(
            OutboxTicketMessageDTO payload,
            TicketDO ticket,
            Map<String, Long> groupIdByCode,
            AiGatewayManager.TriageCallOutcome outcome) {
        boolean firstConsume = outboxManager.tryAcquireIdempotentConsumption(
                payload.getEventId(),
                RabbitMqConstants.CONSUMER_GROUP_TRIAGE,
                payload.getTenantId());
        if (!firstConsume) {
            log.info("Duplicate triage event ignored idempotently: eventId={}", payload.getEventId());
            return;
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (outcome.succeeded() && outcome.response() != null) {
            AiTriageResponseDTO resp = outcome.response();
            TicketPriorityEnum resolvedPriority = safePriority(resp.getPriority(), ticket.getPriority());
            Long resolvedGroupId = groupIdByCode.getOrDefault(resp.getSkillGroupCode(), ticket.getSkillGroupId());
            OffsetDateTime baseTime = ticket.getCreateTime() != null ? ticket.getCreateTime() : now;
            SlaPolicyCalculator.SlaDeadlines deadlines = SlaPolicyCalculator.calculate(resolvedPriority, baseTime);
            String triageJson = writeJsonSafely(resp);

            int updated = ticketMapper.applyTriageOrDegrade(
                    ticket.getId(),
                    ticket.getTenantId(),
                    TicketStatusEnum.TRIAGING.name(),
                    resolvedPriority.name(),
                    resolvedGroupId,
                    triageJson,
                    deadlines.responseDue(),
                    deadlines.resolveDue(),
                    now);

            if (updated == 1) {
                insertEventLog(
                        ticket.getTenantId(),
                        ticket.getId(),
                        "TRIAGE_COMPLETED",
                        TicketStatusEnum.TRIAGING.name(),
                        TicketStatusEnum.PENDING_CLAIM.name(),
                        "AI",
                        triageJson,
                        outcome.traceId());
            }
            recordAiCallLog(ticket, outcome, "SUCCESS", null);
            return;
        }

        // AI 宕机或不可用时平滑降级到 PENDING_CLAIM 人工分拣池，保证工单主链路零 500。
        String reason = outcome.errorCode() != null ? outcome.errorCode() : "AI_TRIAGE_UNAVAILABLE";
        String degradedPayload = "{\"degraded\":true,\"reason\":\"" + reason + "\"}";
        int updated = ticketMapper.applyTriageOrDegrade(
                ticket.getId(),
                ticket.getTenantId(),
                TicketStatusEnum.TRIAGING.name(),
                null,
                null,
                degradedPayload,
                null,
                null,
                now);
        if (updated == 1) {
            insertEventLog(
                    ticket.getTenantId(),
                    ticket.getId(),
                    "TRIAGE_DEGRADED_TO_MANUAL_POOL",
                    TicketStatusEnum.TRIAGING.name(),
                    TicketStatusEnum.PENDING_CLAIM.name(),
                    "SYSTEM",
                    degradedPayload,
                    outcome.traceId());
        }
        recordAiCallLog(ticket, outcome, "DEGRADED", reason);
    }

    private void recordAiCallLog(
            TicketDO ticket,
            AiGatewayManager.TriageCallOutcome outcome,
            String status,
            String errorCode) {
        AiCallLogDO callLog = new AiCallLogDO();
        callLog.setTenantId(ticket.getTenantId());
        callLog.setTicketId(ticket.getId());
        callLog.setTraceId(outcome.traceId());
        callLog.setScene("TRIAGE");
        if (outcome.response() != null && outcome.response().getMeta() != null) {
            AiTriageResponseDTO.AiMetaDTO meta = outcome.response().getMeta();
            callLog.setModelName(meta.getModelName() != null ? meta.getModelName() : "unknown");
            callLog.setPromptTokens(meta.getPromptTokens() != null ? meta.getPromptTokens() : 0);
            callLog.setCompletionTokens(meta.getCompletionTokens() != null ? meta.getCompletionTokens() : 0);
            callLog.setTotalTokens(meta.getTotalTokens() != null ? meta.getTotalTokens() : 0);
            callLog.setLatencyMs(meta.getLatencyMs() != null ? meta.getLatencyMs() : outcome.latencyMs());
        } else {
            callLog.setModelName("degraded");
            callLog.setPromptTokens(0);
            callLog.setCompletionTokens(0);
            callLog.setTotalTokens(0);
            callLog.setLatencyMs(outcome.latencyMs());
        }
        callLog.setStatus(status);
        callLog.setErrorCode(errorCode);
        aiCallLogMapper.insert(callLog);
    }

    private void insertEventLog(
            Long tenantId,
            Long ticketId,
            String eventType,
            String fromStatus,
            String toStatus,
            String operatorType,
            String detailPayload,
            String traceId) {
        TicketEventLogDO eventLog = new TicketEventLogDO();
        eventLog.setTenantId(tenantId);
        eventLog.setTicketId(ticketId);
        eventLog.setEventType(eventType);
        eventLog.setFromStatus(fromStatus);
        eventLog.setToStatus(toStatus);
        eventLog.setOperatorType(operatorType);
        eventLog.setDetailPayload(detailPayload);
        eventLog.setTraceId(traceId);
        ticketEventLogMapper.insert(eventLog);
    }

    private TicketPriorityEnum safePriority(String candidate, String fallback) {
        try {
            return TicketPriorityEnum.fromCode(candidate);
        } catch (IllegalArgumentException ex) {
            return TicketPriorityEnum.fromCode(fallback);
        }
    }

    private String writeJsonSafely(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize triage payload, using fallback JSON", ex);
            return "{}";
        }
    }
}
