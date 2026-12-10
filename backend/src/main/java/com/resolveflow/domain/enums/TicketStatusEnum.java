package com.resolveflow.domain.enums;

/** 工单全生命周期状态枚举。 */
public enum TicketStatusEnum {
    /** 刚创建落库，尚未触发分诊。 */
    CREATED,
    /** 正在异步执行 AI 分诊。 */
    TRIAGING,
    /** 已入大厅等待一线客服抢单。 */
    PENDING_CLAIM,
    /** 客服已接单排查处理中。 */
    IN_PROGRESS,
    /** 触发 AI 高危动作，挂起等待 L2 专家审批。 */
    WAITING_APPROVAL,
    /** 方案已确认解决，等待关闭或自动结单。 */
    RESOLVED,
    /** 终态已关闭，异步触发知识自进化。 */
    CLOSED;

    public static TicketStatusEnum fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Ticket status must not be blank");
        }
        return TicketStatusEnum.valueOf(code.trim().toUpperCase());
    }
}
