package com.resolveflow.messaging.consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.manager.AiGatewayManager;
import com.resolveflow.manager.OutboxManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.KbArticleMapper;
import com.resolveflow.model.dto.AiKbPublishRequestDTO;
import com.resolveflow.model.dto.OutboxKbPublishMessageDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.KbArticleDO;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 知识库 Milvus 发布失败的异步补偿消费者：以 PG 最新版本与权限为准重建向量切片。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbPublishCompensationConsumer {

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() { };

    private final OutboxManager outboxManager;
    private final AiGatewayManager aiGatewayManager;
    private final KbArticleMapper kbArticleMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ResolveFlowProperties properties;

    @RabbitListener(queues = RabbitMqConstants.QUEUE_KB_PUBLISH)
    public void onKbPublishRetry(OutboxKbPublishMessageDTO payload, Message rawMessage, Channel channel) throws IOException {
        long deliveryTag = rawMessage.getMessageProperties().getDeliveryTag();
        if (payload == null || payload.getEventId() == null || payload.getArticleId() == null) {
            channel.basicNack(deliveryTag, false, false);
            return;
        }
        try {
            processIdempotently(payload);
            channel.basicAck(deliveryTag, false);
        } catch (Exception ex) {
            log.error("KB publish compensation failed, routing to DLQ: eventId={}, articleId={}",
                    payload.getEventId(), payload.getArticleId(), ex);
            channel.basicNack(deliveryTag, false, false);
        }
    }

    /** 事务外以 PG 最新版本调用 Python /v1/ai/kb/publish，成功后短事务幂等占位并记台账。 */
    public void processIdempotently(OutboxKbPublishMessageDTO payload) {
        if (!properties.getAi().isKbPublishEnabled()) {
            return;
        }
        // 发起远程向量化前先做轻量只读预检，防止 MQ 重投引发重复 Embedding 计费。
        if (outboxManager.isEventAlreadyConsumed(payload.getEventId(), RabbitMqConstants.CONSUMER_GROUP_KB_PUBLISH)) {
            log.info("Duplicate KB compensation event pre-skipped: eventId={}", payload.getEventId());
            return;
        }

        // 始终回查 PG 最新 kb_article：保证同步到 Milvus 的是最新的 activeVersion 与 acl_tags，绝不回退权限。
        KbArticleDO article = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getId, payload.getArticleId())
                .eq(KbArticleDO::getTenantId, payload.getTenantId()));
        if (article == null) {
            log.warn("KB article not found during compensation: articleId={}", payload.getArticleId());
            return;
        }

        List<String> tags = parseTags(article.getAclTags());
        AiKbPublishRequestDTO req = AiKbPublishRequestDTO.builder()
                .tenantId(String.valueOf(article.getTenantId()))
                .articleId(article.getId())
                .version(article.getActiveVersion())
                .docType("SOP_MANUAL")
                .title(article.getTitle())
                .contentMd(article.getContentMd())
                .aclTags(tags)
                .sourceTicketId(article.getSourceTicketId())
                .build();

        AiGatewayManager.KbPublishCallOutcome outcome = aiGatewayManager.callKbPublish(req, payload.getTraceId());
        if (!outcome.succeeded()) {
            recordCallLog(article, payload.getOperatorId(), outcome, "FAILED");
            throw new IllegalStateException("KB Milvus compensation still failing: " + outcome.errorCode());
        }

        transactionTemplate.executeWithoutResult(status -> {
            boolean first = outboxManager.tryAcquireIdempotentConsumption(
                    payload.getEventId(),
                    RabbitMqConstants.CONSUMER_GROUP_KB_PUBLISH,
                    payload.getTenantId());
            if (!first) {
                return;
            }
            recordCallLog(article, payload.getOperatorId(), outcome, "SUCCESS");
        });
    }

    private void recordCallLog(
            KbArticleDO article,
            Long operatorId,
            AiGatewayManager.KbPublishCallOutcome outcome,
            String status) {
        AiCallLogDO callLog = new AiCallLogDO();
        callLog.setTenantId(article.getTenantId());
        callLog.setTicketId(article.getSourceTicketId());
        callLog.setUserId(operatorId);
        callLog.setTraceId(outcome.traceId());
        callLog.setScene("KB_PUBLISH");
        if (outcome.response() != null && outcome.response().getMeta() != null) {
            callLog.setModelName(outcome.response().getMeta().getModelName());
            callLog.setPromptTokens(outcome.response().getMeta().getPromptTokens());
            callLog.setCompletionTokens(0);
            callLog.setTotalTokens(outcome.response().getMeta().getTotalTokens());
            callLog.setLatencyMs(outcome.response().getMeta().getLatencyMs());
        } else {
            callLog.setModelName("text-embedding-v3");
            callLog.setPromptTokens(0);
            callLog.setCompletionTokens(0);
            callLog.setTotalTokens(0);
            callLog.setLatencyMs(outcome.latencyMs());
        }
        callLog.setStatus(status);
        callLog.setErrorCode(outcome.errorCode());
        aiCallLogMapper.insert(callLog);
    }

    private List<String> parseTags(String json) {
        if (json == null || json.isBlank()) {
            return List.of("PUBLIC");
        }
        try {
            List<String> parsed = objectMapper.readValue(json, STRING_LIST_TYPE);
            return parsed == null || parsed.isEmpty() ? List.of("PUBLIC") : parsed;
        } catch (Exception ex) {
            log.warn("Failed to parse acl_tags during KB compensation: {}", ex.getMessage());
            return List.of("PUBLIC");
        }
    }
}
