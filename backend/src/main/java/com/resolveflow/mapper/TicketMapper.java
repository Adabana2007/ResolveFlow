package com.resolveflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.resolveflow.model.entity.TicketDO;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 工单主表数据访问接口，承载高并发抢单与 SLA 幂等升级条件更新。 */
public interface TicketMapper extends BaseMapper<TicketDO> {

    /** 并发抢单乐观锁条件更新；仅当工单仍为 PENDING_CLAIM 且版本号匹配时生效，返回 1 表示抢单成功。 */
    int claimTicketOptimistically(
            @Param("ticketId") Long ticketId,
            @Param("tenantId") Long tenantId,
            @Param("assigneeId") Long assigneeId,
            @Param("expectedVersion") Integer expectedVersion,
            @Param("now") OffsetDateTime now);

    /** 乐观锁条件流转工单状态并同步更新相关终态时间戳。 */
    int transitionStatusOptimistically(
            @Param("ticketId") Long ticketId,
            @Param("tenantId") Long tenantId,
            @Param("fromStatus") String fromStatus,
            @Param("toStatus") String toStatus,
            @Param("expectedVersion") Integer expectedVersion,
            @Param("resolvedTime") OffsetDateTime resolvedTime,
            @Param("closedTime") OffsetDateTime closedTime,
            @Param("clearAssignee") boolean clearAssignee,
            @Param("now") OffsetDateTime now);

    /** 应用 AI 分诊结果或降级结果，将工单安全推进至 PENDING_CLAIM 人工抢单池。 */
    int applyTriageOrDegrade(
            @Param("ticketId") Long ticketId,
            @Param("tenantId") Long tenantId,
            @Param("expectedStatus") String expectedStatus,
            @Param("priority") String priority,
            @Param("skillGroupId") Long skillGroupId,
            @Param("triagePayloadJson") String triagePayloadJson,
            @Param("slaResponseDue") OffsetDateTime slaResponseDue,
            @Param("slaResolveDue") OffsetDateTime slaResolveDue,
            @Param("now") OffsetDateTime now);

    /** 命中 idx_ticket_sla_scan 部分索引，扫描已过解决截止时间且尚未升级的活跃工单。 */
    List<TicketDO> listOverdueTicketsForEscalation(
            @Param("now") OffsetDateTime now,
            @Param("limit") int limit);

    /** 幂等执行 SLA 超时升级；通过 is_sla_escalated = FALSE 与版本号双重条件防止重复升级。 */
    int escalateSlaIdempotently(
            @Param("ticketId") Long ticketId,
            @Param("newPriority") String newPriority,
            @Param("expectedVersion") Integer expectedVersion,
            @Param("now") OffsetDateTime now);
}
