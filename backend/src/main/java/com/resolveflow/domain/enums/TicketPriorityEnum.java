package com.resolveflow.domain.enums;

/** 工单优先级枚举（P0 最高、P3 最低），决定 SLA 倒计时与超时升级步长。 */
public enum TicketPriorityEnum {
    /** 紧急阻断故障。 */
    P0,
    /** 高优核心功能异常。 */
    P1,
    /** 普通业务缺陷。 */
    P2,
    /** 低优咨询或一般问题。 */
    P3;

    /** 返回 SLA 超时升级后的下一级优先级，P0 保持不变。 */
    public TicketPriorityEnum escalate() {
        return switch (this) {
            case P3 -> P2;
            case P2 -> P1;
            case P1, P0 -> P0;
        };
    }

    public static TicketPriorityEnum fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Ticket priority must not be blank");
        }
        return TicketPriorityEnum.valueOf(code.trim().toUpperCase());
    }
}
