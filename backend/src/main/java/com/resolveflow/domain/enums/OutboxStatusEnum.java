package com.resolveflow.domain.enums;

/** Outbox 本地消息投递状态枚举。 */
public enum OutboxStatusEnum {
    /** 待中继扫描投递。 */
    PENDING,
    /** Broker 已确认接收。 */
    SENT,
    /** 超过最大重试次数进入失败终态。 */
    FAILED
}
