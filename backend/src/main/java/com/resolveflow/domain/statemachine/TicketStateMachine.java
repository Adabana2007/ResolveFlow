package com.resolveflow.domain.statemachine;

import com.resolveflow.domain.enums.TicketStatusEnum;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 维护工单合法状态流转矩阵，阻止跳跃状态或非法回退破坏业务不变量。 */
public final class TicketStateMachine {

    private static final Map<TicketStatusEnum, Set<TicketStatusEnum>> ALLOWED_TRANSITIONS =
            new EnumMap<>(TicketStatusEnum.class);

    static {
        // 允许 CREATED 直接进入 PENDING_CLAIM：AI 分诊关闭或降级时工单可直接落人工池。
        ALLOWED_TRANSITIONS.put(
                TicketStatusEnum.CREATED,
                EnumSet.of(TicketStatusEnum.TRIAGING, TicketStatusEnum.PENDING_CLAIM));
        ALLOWED_TRANSITIONS.put(
                TicketStatusEnum.TRIAGING,
                EnumSet.of(TicketStatusEnum.PENDING_CLAIM));
        ALLOWED_TRANSITIONS.put(
                TicketStatusEnum.PENDING_CLAIM,
                EnumSet.of(TicketStatusEnum.IN_PROGRESS));
        ALLOWED_TRANSITIONS.put(
                TicketStatusEnum.IN_PROGRESS,
                EnumSet.of(
                        TicketStatusEnum.WAITING_APPROVAL,
                        TicketStatusEnum.RESOLVED,
                        TicketStatusEnum.PENDING_CLAIM));
        ALLOWED_TRANSITIONS.put(
                TicketStatusEnum.WAITING_APPROVAL,
                EnumSet.of(TicketStatusEnum.IN_PROGRESS, TicketStatusEnum.RESOLVED));
        ALLOWED_TRANSITIONS.put(
                TicketStatusEnum.RESOLVED,
                EnumSet.of(TicketStatusEnum.CLOSED, TicketStatusEnum.IN_PROGRESS));
        // CLOSED 为不可逆终态，保证结单后的知识自进化事件只触发一次。
        ALLOWED_TRANSITIONS.put(TicketStatusEnum.CLOSED, EnumSet.noneOf(TicketStatusEnum.class));
    }

    private TicketStateMachine() {
    }

    public static boolean canTransition(TicketStatusEnum from, TicketStatusEnum to) {
        Objects.requireNonNull(from, "from status must not be null");
        Objects.requireNonNull(to, "to status must not be null");
        return ALLOWED_TRANSITIONS.getOrDefault(from, EnumSet.noneOf(TicketStatusEnum.class)).contains(to);
    }

    /** 校验状态迁移合法性，不合法时抛出 IllegalStateException 供应用层转为 409 冲突。 */
    public static void assertTransitionAllowed(TicketStatusEnum from, TicketStatusEnum to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException(
                    "Illegal ticket status transition: " + from.name() + " -> " + to.name());
        }
    }
}
