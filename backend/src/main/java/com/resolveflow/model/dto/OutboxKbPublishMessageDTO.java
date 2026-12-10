package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 经 Outbox 与 RabbitMQ 流转的知识库 Milvus 索引补偿同步事件载荷。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class OutboxKbPublishMessageDTO {

    private String eventId;
    private Long tenantId;
    private Long articleId;
    /** 触发补偿时 PG 中的目标版本号；消费端读取最新 PG 状态以防旧版本覆盖新权限。 */
    private Integer targetVersion;
    private Long operatorId;
    private String traceId;
}
