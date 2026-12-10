package com.resolveflow.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.resolveflow.domain.enums.TicketPriorityEnum;
import com.resolveflow.domain.sla.SlaPolicyCalculator;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** SLA 截止时间计算与优先级升级阶梯单元测试。 */
class SlaPolicyCalculatorTest {

    @Test
    void shouldCalculateDeadlinesPerPriority() {
        OffsetDateTime base = OffsetDateTime.of(2026, 12, 9, 10, 0, 0, 0, ZoneOffset.UTC);

        SlaPolicyCalculator.SlaDeadlines p0 = SlaPolicyCalculator.calculate(TicketPriorityEnum.P0, base);
        assertThat(p0.responseDue()).isEqualTo(base.plusMinutes(15));
        assertThat(p0.resolveDue()).isEqualTo(base.plusHours(2));

        SlaPolicyCalculator.SlaDeadlines p1 = SlaPolicyCalculator.calculate(TicketPriorityEnum.P1, base);
        assertThat(p1.responseDue()).isEqualTo(base.plusMinutes(30));
        assertThat(p1.resolveDue()).isEqualTo(base.plusHours(4));

        SlaPolicyCalculator.SlaDeadlines p2 = SlaPolicyCalculator.calculate(TicketPriorityEnum.P2, base);
        assertThat(p2.responseDue()).isEqualTo(base.plusHours(2));
        assertThat(p2.resolveDue()).isEqualTo(base.plusHours(24));

        SlaPolicyCalculator.SlaDeadlines p3 = SlaPolicyCalculator.calculate(TicketPriorityEnum.P3, base);
        assertThat(p3.responseDue()).isEqualTo(base.plusHours(4));
        assertThat(p3.resolveDue()).isEqualTo(base.plusHours(72));
    }

    @Test
    void shouldEscalatePriorityStepByStepAndCapAtP0() {
        assertThat(TicketPriorityEnum.P3.escalate()).isEqualTo(TicketPriorityEnum.P2);
        assertThat(TicketPriorityEnum.P2.escalate()).isEqualTo(TicketPriorityEnum.P1);
        assertThat(TicketPriorityEnum.P1.escalate()).isEqualTo(TicketPriorityEnum.P0);
        assertThat(TicketPriorityEnum.P0.escalate()).isEqualTo(TicketPriorityEnum.P0);
    }
}
