package com.resolveflow.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.resolveflow.domain.enums.TicketStatusEnum;
import com.resolveflow.domain.statemachine.TicketStateMachine;
import org.junit.jupiter.api.Test;

/** 工单状态机纯领域单元测试。 */
class TicketStateMachineTest {

    @Test
    void shouldAllowValidLifecycleTransitions() {
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.CREATED, TicketStatusEnum.TRIAGING)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.CREATED, TicketStatusEnum.PENDING_CLAIM)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.TRIAGING, TicketStatusEnum.PENDING_CLAIM)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.PENDING_CLAIM, TicketStatusEnum.IN_PROGRESS)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.IN_PROGRESS, TicketStatusEnum.WAITING_APPROVAL)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.WAITING_APPROVAL, TicketStatusEnum.IN_PROGRESS)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.IN_PROGRESS, TicketStatusEnum.RESOLVED)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.RESOLVED, TicketStatusEnum.CLOSED)).isTrue();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.RESOLVED, TicketStatusEnum.IN_PROGRESS)).isTrue();
    }

    @Test
    void shouldRejectIllegalJumpsAndTerminalModifications() {
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.PENDING_CLAIM, TicketStatusEnum.CLOSED)).isFalse();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.IN_PROGRESS, TicketStatusEnum.CLOSED)).isFalse();
        assertThat(TicketStateMachine.canTransition(TicketStatusEnum.CLOSED, TicketStatusEnum.IN_PROGRESS)).isFalse();

        assertThatThrownBy(() -> TicketStateMachine.assertTransitionAllowed(
                TicketStatusEnum.IN_PROGRESS, TicketStatusEnum.CLOSED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IN_PROGRESS -> CLOSED");
    }
}
