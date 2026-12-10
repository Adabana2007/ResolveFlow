package com.resolveflow.domain.sla;

import com.resolveflow.domain.enums.TicketPriorityEnum;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;

/** 根据工单优先级计算 SLA 首次响应截止时间与最终解决截止时间。 */
public final class SlaPolicyCalculator {

    private SlaPolicyCalculator() {
    }

    /** 基于基准时间与优先级计算 SLA 双截止时间。 */
    public static SlaDeadlines calculate(TicketPriorityEnum priority, OffsetDateTime baseTime) {
        Objects.requireNonNull(priority, "priority must not be null");
        Objects.requireNonNull(baseTime, "baseTime must not be null");

        return switch (priority) {
            case P0 -> new SlaDeadlines(
                    baseTime.plus(Duration.ofMinutes(15)),
                    baseTime.plus(Duration.ofHours(2)));
            case P1 -> new SlaDeadlines(
                    baseTime.plus(Duration.ofMinutes(30)),
                    baseTime.plus(Duration.ofHours(4)));
            case P2 -> new SlaDeadlines(
                    baseTime.plus(Duration.ofHours(2)),
                    baseTime.plus(Duration.ofHours(24)));
            case P3 -> new SlaDeadlines(
                    baseTime.plus(Duration.ofHours(4)),
                    baseTime.plus(Duration.ofHours(72)));
        };
    }

    /** 封装单张工单的响应截止时间与解决截止时间。 */
    public record SlaDeadlines(OffsetDateTime responseDue, OffsetDateTime resolveDue) {
    }
}
