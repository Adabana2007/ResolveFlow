package com.resolveflow.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.mapper.ConsumedEventMapper;
import com.resolveflow.mapper.OutboxEventMapper;
import com.resolveflow.model.dto.OutboxKbPublishMessageDTO;
import com.resolveflow.model.dto.OutboxTicketMessageDTO;
import com.resolveflow.model.entity.ConsumedEventDO;
import com.resolveflow.model.entity.OutboxEventDO;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 封装 Outbox 本地消息写入与消费端幂等占位，保障业务事务与 MQ 投递最终一致性。 */
@Component
@RequiredArgsConstructor
public class OutboxManager {

    private final OutboxEventMapper outboxEventMapper;
    private final ConsumedEventMapper consumedEventMapper;
    private final ObjectMapper objectMapper;

    /**
     * 在当前活动业务事务内写入 Outbox 事件；强制 MANDATORY 确保与业务表同提交同回滚。
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public OutboxEventDO recordTicketEventInCurrentTx(
            Long tenantId,
            Long ticketId,
            String ticketNo,
            String eventType,
            String routingKey) {
        String eventId = UUID.randomUUID().toString();
        String traceId = MDC.get("traceId");
        OutboxTicketMessageDTO payloadDto = OutboxTicketMessageDTO.builder()
                .eventId(eventId)
                .tenantId(tenantId)
                .ticketId(ticketId)
                .ticketNo(ticketNo)
                .eventType(eventType)
                .traceId(traceId)
                .build();

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payloadDto);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload for ticketId=" + ticketId, ex);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OutboxEventDO entity = new OutboxEventDO();
        entity.setEventId(eventId);
        entity.setTenantId(tenantId);
        entity.setAggregateType("TICKET");
        entity.setAggregateId(ticketId);
        entity.setEventType(eventType);
        entity.setRoutingKey(routingKey);
        entity.setPayload(payloadJson);
        entity.setTraceId(traceId);
        entity.setStatus("PENDING");
        entity.setRetryCount(0);
        entity.setNextRetryTime(now);
        outboxEventMapper.insert(entity);
        return entity;
    }

    /**
     * 写入知识库 Milvus 同步失败后的 Outbox 补偿事件；可在 AfterCommit 回调内独立提交，供异步队列重试收敛。
     */
    @Transactional(rollbackFor = Exception.class)
    public OutboxEventDO recordKbPublishCompensationEvent(
            Long tenantId,
            Long articleId,
            Integer targetVersion,
            Long operatorId,
            String traceId) {
        String eventId = UUID.randomUUID().toString();
        OutboxKbPublishMessageDTO payloadDto = OutboxKbPublishMessageDTO.builder()
                .eventId(eventId)
                .tenantId(tenantId)
                .articleId(articleId)
                .targetVersion(targetVersion)
                .operatorId(operatorId)
                .traceId(traceId)
                .build();

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payloadDto);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize KB compensation outbox payload for articleId=" + articleId, ex);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OutboxEventDO entity = new OutboxEventDO();
        entity.setEventId(eventId);
        entity.setTenantId(tenantId);
        entity.setAggregateType("KB_ARTICLE");
        entity.setAggregateId(articleId);
        entity.setEventType("KB_PUBLISH_RETRY");
        entity.setRoutingKey(RabbitMqConstants.ROUTING_KEY_KB_PUBLISH);
        entity.setPayload(payloadJson);
        entity.setTraceId(traceId);
        entity.setStatus("PENDING");
        entity.setRetryCount(0);
        entity.setNextRetryTime(now);
        outboxEventMapper.insert(entity);
        return entity;
    }

    /**
     * 调用高成本外部 LLM/Embedding 前的轻量只读幂等预检；用 LIMIT 1 替代 COUNT(*) 挡掉 MQ 重复投递。
     */
    public boolean isEventAlreadyConsumed(String eventId, String consumerGroup) {
        if (eventId == null || eventId.isBlank() || consumerGroup == null || consumerGroup.isBlank()) {
            return false;
        }
        ConsumedEventDO existing = consumedEventMapper.selectOne(new LambdaQueryWrapper<ConsumedEventDO>()
                .select(ConsumedEventDO::getId)
                .eq(ConsumedEventDO::getEventId, eventId)
                .eq(ConsumedEventDO::getConsumerGroup, consumerGroup)
                .last("LIMIT 1"));
        return existing != null;
    }

    /**
     * 在消费端事务内原子占位幂等记录；返回 true 表示首次消费，false 表示重复投递应直接跳过。
     */
    public boolean tryAcquireIdempotentConsumption(String eventId, String consumerGroup, Long tenantId) {
        // 使用 PG ON CONFLICT DO NOTHING 而非先插再 catch 唯一键：避免同一 PG 事务进入 aborted 状态。
        int inserted = consumedEventMapper.insertIgnoreConflict(
                eventId,
                consumerGroup,
                tenantId,
                OffsetDateTime.now(ZoneOffset.UTC));
        return inserted == 1;
    }
}
