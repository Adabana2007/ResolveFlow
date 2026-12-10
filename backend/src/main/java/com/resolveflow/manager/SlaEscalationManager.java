package com.resolveflow.manager;

import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.domain.enums.TicketPriorityEnum;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** SLA 超时定时扫描与幂等自动升级管理器。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlaEscalationManager {

    private final TicketMapper ticketMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final TransactionTemplate transactionTemplate;
    private final ResolveFlowProperties properties;

    /** 扫描已过解决截止时间且尚未升级的工单并逐单幂等升级，返回本次成功升级数。 */
    @Scheduled(fixedDelayString = "${resolveflow.sla.scan-fixed-delay-ms:30000}")
    public int scanAndEscalateOverdueTickets() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int batchSize = properties.getSla().getBatchSize();
        List<TicketDO> overdueList = ticketMapper.listOverdueTicketsForEscalation(now, batchSize);
        if (overdueList == null || overdueList.isEmpty()) {
            return 0;
        }

        int escalatedCount = 0;
        for (TicketDO ticket : overdueList) {
            try {
                Boolean escalated = transactionTemplate.execute(status -> escalateSingleTicket(ticket, now));
                if (Boolean.TRUE.equals(escalated)) {
                    escalatedCount++;
                }
            } catch (Exception ex) {
                // 单张工单升级失败只记录告警，不能中断整批其他超时工单的升级扫描。
                log.error("Failed to escalate overdue ticket: ticketId={}", ticket.getId(), ex);
            }
        }
        return escalatedCount;
    }

    private boolean escalateSingleTicket(TicketDO ticket, OffsetDateTime now) {
        TicketPriorityEnum currentPriority = TicketPriorityEnum.fromCode(ticket.getPriority());
        TicketPriorityEnum nextPriority = currentPriority.escalate();

        // 依赖 is_sla_escalated = FALSE 与 version 双重条件更新：多实例并发扫表时仅 1 次生效。
        int updated = ticketMapper.escalateSlaIdempotently(
                ticket.getId(),
                nextPriority.name(),
                ticket.getVersion(),
                now);
        if (updated != 1) {
            return false;
        }

        TicketEventLogDO logEntity = new TicketEventLogDO();
        logEntity.setTenantId(ticket.getTenantId());
        logEntity.setTicketId(ticket.getId());
        logEntity.setEventType("SLA_ESCALATED");
        logEntity.setFromStatus(ticket.getStatus());
        logEntity.setToStatus(ticket.getStatus());
        logEntity.setOperatorType("SYSTEM");
        logEntity.setDetailPayload("{\"fromPriority\":\"" + currentPriority.name()
                + "\",\"toPriority\":\"" + nextPriority.name() + "\"}");
        logEntity.setTraceId(MDC.get("traceId"));
        ticketEventLogMapper.insert(logEntity);
        return true;
    }
}
