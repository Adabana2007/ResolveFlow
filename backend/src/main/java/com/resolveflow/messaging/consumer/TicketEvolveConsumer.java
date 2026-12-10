package com.resolveflow.messaging.consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.manager.AiGatewayManager;
import com.resolveflow.manager.OutboxManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.KbDraftMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.TicketCommentMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.dto.AiDiagnoseStreamRequestDTO;
import com.resolveflow.model.dto.AiEvolveSopRequestDTO;
import com.resolveflow.model.dto.AiEvolveSopResponseDTO;
import com.resolveflow.model.dto.AiTriageResponseDTO;
import com.resolveflow.model.dto.OutboxTicketMessageDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.KbDraftDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.TicketCommentDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 结单知识自进化异步消费者：事务外调用 Python 四步提炼管道，短事务内幂等写入 kb_draft。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TicketEvolveConsumer {

    private final OutboxManager outboxManager;
    private final AiGatewayManager aiGatewayManager;
    private final TicketMapper ticketMapper;
    private final TicketCommentMapper ticketCommentMapper;
    private final SkillGroupMapper skillGroupMapper;
    private final KbDraftMapper kbDraftMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ResolveFlowProperties properties;

    @RabbitListener(queues = RabbitMqConstants.QUEUE_TICKET_EVOLVE)
    public void onTicketClosed(OutboxTicketMessageDTO payload, Message rawMessage, Channel channel) throws IOException {
        long deliveryTag = rawMessage.getMessageProperties().getDeliveryTag();
        if (payload == null || payload.getEventId() == null || payload.getTicketId() == null) {
            channel.basicNack(deliveryTag, false, false);
            return;
        }
        try {
            processIdempotently(payload);
            channel.basicAck(deliveryTag, false);
        } catch (Exception ex) {
            log.error("Ticket evolve consumer failed, routing to DLQ: eventId={}", payload.getEventId(), ex);
            channel.basicNack(deliveryTag, false, false);
        }
    }

    /** 事务外调用 Python /v1/ai/evolve/sop，短事务内完成幂等落库与草稿生成。 */
    public void processIdempotently(OutboxTicketMessageDTO payload) {
        // 调用高成本 LLM 提炼前先做只读幂等预检：挡掉 MQ 重投避免重复消耗 Token，事务内再用 ON CONFLICT 兜底并发。
        if (outboxManager.isEventAlreadyConsumed(payload.getEventId(), RabbitMqConstants.CONSUMER_GROUP_EVOLVE)) {
            log.info("Duplicate evolve event pre-skipped before LLM call: eventId={}", payload.getEventId());
            return;
        }

        TicketDO ticket = ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getId,
                        TicketDO::getTenantId,
                        TicketDO::getTicketNo,
                        TicketDO::getTitle,
                        TicketDO::getDescription,
                        TicketDO::getErrorLog,
                        TicketDO::getSkillGroupId)
                .eq(TicketDO::getId, payload.getTicketId())
                .eq(TicketDO::getTenantId, payload.getTenantId()));
        if (ticket == null) {
            return;
        }

        String skillGroupCode = resolveSkillGroupCode(ticket.getTenantId(), ticket.getSkillGroupId());
        List<TicketCommentDO> comments = ticketCommentMapper.selectList(
                new LambdaQueryWrapper<TicketCommentDO>()
                        .select(
                                TicketCommentDO::getVisibility,
                                TicketCommentDO::getContent,
                                TicketCommentDO::getCreateTime)
                        .eq(TicketCommentDO::getTenantId, ticket.getTenantId())
                        .eq(TicketCommentDO::getTicketId, ticket.getId())
                        .orderByAsc(TicketCommentDO::getCreateTime));

        List<AiDiagnoseStreamRequestDTO.TicketMessageDTO> commentDtos = comments == null
                ? List.of()
                : comments.stream()
                        .map(c -> AiDiagnoseStreamRequestDTO.TicketMessageDTO.builder()
                                .authorRole("TEAM_OR_CUSTOMER")
                                .visibility(c.getVisibility())
                                .content(c.getContent())
                                .createTime(c.getCreateTime())
                                .build())
                        .toList();

        // 严禁在数据库事务内发起远程 LLM 提炼请求：事务外完成后再开启短事务幂等落草稿表。
        AiGatewayManager.EvolveCallOutcome outcome = invokeEvolveIfEnabled(
                ticket, skillGroupCode, commentDtos, payload.getTraceId());

        transactionTemplate.executeWithoutResult(status ->
                applyOutcomeIdempotentlyInTx(payload, ticket, outcome));
    }

    private AiGatewayManager.EvolveCallOutcome invokeEvolveIfEnabled(
            TicketDO ticket,
            String skillGroupCode,
            List<AiDiagnoseStreamRequestDTO.TicketMessageDTO> comments,
            String inheritedTraceId) {
        if (!properties.getAi().isEvolveEnabled()) {
            String fallbackTraceId = inheritedTraceId != null && !inheritedTraceId.isBlank()
                    ? inheritedTraceId
                    : UUID.randomUUID().toString().replace("-", "");
            return AiGatewayManager.EvolveCallOutcome.degraded("AI_EVOLVE_DISABLED", fallbackTraceId, 0);
        }

        AiEvolveSopRequestDTO req = AiEvolveSopRequestDTO.builder()
                .tenantId(String.valueOf(ticket.getTenantId()))
                .ticketId(ticket.getId())
                .ticketNo(ticket.getTicketNo())
                .skillGroupCode(skillGroupCode)
                .title(ticket.getTitle())
                .description(ticket.getDescription())
                .errorLog(ticket.getErrorLog())
                .comments(comments)
                .build();
        return aiGatewayManager.callEvolveSop(req, inheritedTraceId);
    }

    private void applyOutcomeIdempotentlyInTx(
            OutboxTicketMessageDTO payload,
            TicketDO ticket,
            AiGatewayManager.EvolveCallOutcome outcome) {
        boolean firstConsume = outboxManager.tryAcquireIdempotentConsumption(
                payload.getEventId(),
                RabbitMqConstants.CONSUMER_GROUP_EVOLVE,
                payload.getTenantId());
        if (!firstConsume) {
            log.info("Duplicate evolve event ignored idempotently: eventId={}", payload.getEventId());
            return;
        }

        if (outcome.succeeded() && outcome.response() != null) {
            AiEvolveSopResponseDTO resp = outcome.response();
            boolean worthSaving = Boolean.TRUE.equals(resp.getWorthSaving())
                    && resp.getStructuredSop() != null
                    && !"SKIPPED".equalsIgnoreCase(resp.getDedupAction());

            if (worthSaving) {
                KbDraftDO existing = kbDraftMapper.selectOne(new LambdaQueryWrapper<KbDraftDO>()
                        .select(KbDraftDO::getId)
                        .eq(KbDraftDO::getTenantId, ticket.getTenantId())
                        .eq(KbDraftDO::getSourceTicketId, ticket.getId())
                        .last("LIMIT 1"));
                if (existing == null) {
                    KbDraftDO draft = new KbDraftDO();
                    draft.setTenantId(ticket.getTenantId());
                    draft.setSourceTicketId(ticket.getId());
                    draft.setTitle(resp.getStructuredSop().getTitle());
                    draft.setStructuredSop(writeJsonSafely(resp.getStructuredSop()));
                    draft.setDedupAction(resp.getDedupAction());
                    draft.setMatchedArticleId(resp.getMatchedArticleId());
                    draft.setSimilarityScore(resp.getSimilarityScore());
                    draft.setReviewStatus("PENDING");
                    draft.setVersion(0);
                    kbDraftMapper.insert(draft);

                    insertEventLog(
                            ticket.getTenantId(),
                            ticket.getId(),
                            "SOP_DRAFT_GENERATED",
                            "AI",
                            "{\"draftId\":" + draft.getId()
                                    + ",\"dedupAction\":\"" + draft.getDedupAction() + "\"}",
                            outcome.traceId());
                }
            } else {
                insertEventLog(
                        ticket.getTenantId(),
                        ticket.getId(),
                        "SOP_EVOLVE_SKIPPED",
                        "AI",
                        "{\"dedupAction\":\"SKIPPED\"}",
                        outcome.traceId());
            }
            recordAiCallLog(ticket, outcome, "SUCCESS", null);
            return;
        }

        String reason = outcome.errorCode() != null ? outcome.errorCode() : "AI_EVOLVE_UNAVAILABLE";
        insertEventLog(
                ticket.getTenantId(),
                ticket.getId(),
                "EVOLVE_DEGRADED",
                "SYSTEM",
                "{\"reason\":\"" + reason + "\"}",
                outcome.traceId());
        recordAiCallLog(ticket, outcome, "DEGRADED", reason);
    }

    private String resolveSkillGroupCode(Long tenantId, Long skillGroupId) {
        if (skillGroupId == null) {
            return "API_BACKEND";
        }
        SkillGroupDO group = skillGroupMapper.selectOne(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getGroupCode)
                .eq(SkillGroupDO::getTenantId, tenantId)
                .eq(SkillGroupDO::getId, skillGroupId));
        return group != null && group.getGroupCode() != null ? group.getGroupCode() : "API_BACKEND";
    }

    private void recordAiCallLog(
            TicketDO ticket,
            AiGatewayManager.EvolveCallOutcome outcome,
            String status,
            String errorCode) {
        AiCallLogDO callLog = new AiCallLogDO();
        callLog.setTenantId(ticket.getTenantId());
        callLog.setTicketId(ticket.getId());
        callLog.setTraceId(outcome.traceId());
        callLog.setScene("EVOLVE");
        if (outcome.response() != null && outcome.response().getMeta() != null) {
            AiTriageResponseDTO.AiMetaDTO meta = outcome.response().getMeta();
            callLog.setModelName(meta.getModelName() != null ? meta.getModelName() : "qwen-plus");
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
            String operatorType,
            String detailPayload,
            String traceId) {
        TicketEventLogDO eventLog = new TicketEventLogDO();
        eventLog.setTenantId(tenantId);
        eventLog.setTicketId(ticketId);
        eventLog.setEventType(eventType);
        eventLog.setFromStatus("CLOSED");
        eventLog.setToStatus("CLOSED");
        eventLog.setOperatorType(operatorType);
        eventLog.setDetailPayload(detailPayload);
        eventLog.setTraceId(traceId);
        ticketEventLogMapper.insert(eventLog);
    }

    private String writeJsonSafely(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize structured SOP JSON", ex);
            return "{}";
        }
    }
}
