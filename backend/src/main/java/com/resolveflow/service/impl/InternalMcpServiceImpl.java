package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.vo.McpCustomerAccountVO;
import com.resolveflow.model.vo.McpCustomerTicketsVO;
import com.resolveflow.model.vo.McpServicesHealthVO;
import com.resolveflow.service.InternalMcpService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 专供 Python FastMCP 只读工具消费的查询服务实现，强制 readOnly 事务与租户隔离。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InternalMcpServiceImpl implements InternalMcpService {

    private static final int MAX_TICKET_LIMIT = 20;

    private final TicketMapper ticketMapper;
    private final SysUserMapper sysUserMapper;
    private final SkillGroupMapper skillGroupMapper;

    @Override
    public McpCustomerTicketsVO getCustomerTickets(Long tenantId, Long customerId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_TICKET_LIMIT));
        List<TicketDO> rows = ticketMapper.selectList(new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getId,
                        TicketDO::getTicketNo,
                        TicketDO::getTitle,
                        TicketDO::getStatus,
                        TicketDO::getPriority,
                        TicketDO::getSkillGroupId,
                        TicketDO::getCreateTime)
                .eq(TicketDO::getTenantId, tenantId)
                .eq(TicketDO::getCreatorId, customerId)
                .orderByDesc(TicketDO::getCreateTime)
                .last("LIMIT " + safeLimit));

        if (rows == null || rows.isEmpty()) {
            return McpCustomerTicketsVO.builder()
                    .customerId(customerId)
                    .tickets(List.of())
                    .build();
        }

        Set<Long> groupIds = rows.stream()
                .map(TicketDO::getSkillGroupId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> codeById = groupIds.isEmpty()
                ? Map.of()
                : skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                                .select(SkillGroupDO::getId, SkillGroupDO::getGroupCode)
                                .eq(SkillGroupDO::getTenantId, tenantId)
                                .in(SkillGroupDO::getId, groupIds))
                        .stream()
                        .collect(Collectors.toMap(SkillGroupDO::getId, SkillGroupDO::getGroupCode, (a, b) -> a));

        List<McpCustomerTicketsVO.TicketItem> items = rows.stream()
                .map(t -> McpCustomerTicketsVO.TicketItem.builder()
                        .ticketId(t.getId())
                        .ticketNo(t.getTicketNo())
                        .title(t.getTitle())
                        .status(t.getStatus())
                        .priority(t.getPriority())
                        .skillGroupCode(t.getSkillGroupId() != null ? codeById.get(t.getSkillGroupId()) : null)
                        .createTime(t.getCreateTime())
                        .build())
                .toList();

        return McpCustomerTicketsVO.builder()
                .customerId(customerId)
                .tickets(items)
                .build();
    }

    @Override
    public McpCustomerAccountVO getCustomerAccount(Long tenantId, Long customerId) {
        // 显式排除 passwordHash 与 email：仅向 MCP 工具暴露客户等级与状态，降低提示词注入泄密面。
        SysUserDO user = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(
                        SysUserDO::getId,
                        SysUserDO::getDisplayName,
                        SysUserDO::getCustomerTier,
                        SysUserDO::getStatus)
                .eq(SysUserDO::getTenantId, tenantId)
                .eq(SysUserDO::getId, customerId));
        if (user == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "Customer not found in tenant: " + customerId);
        }

        Long openCount = ticketMapper.selectCount(new LambdaQueryWrapper<TicketDO>()
                .eq(TicketDO::getTenantId, tenantId)
                .eq(TicketDO::getCreatorId, customerId)
                .notIn(TicketDO::getStatus, List.of("RESOLVED", "CLOSED")));

        return McpCustomerAccountVO.builder()
                .customerId(user.getId())
                .displayName(user.getDisplayName())
                .customerTier(user.getCustomerTier())
                .status(user.getStatus())
                .openTicketCount(openCount == null ? 0 : openCount.intValue())
                .build();
    }

    @Override
    public McpServicesHealthVO getServicesHealth(String serviceName) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<McpServicesHealthVO.ServiceHealthItem> snapshot = List.of(
                McpServicesHealthVO.ServiceHealthItem.builder()
                        .serviceName("payment-gateway")
                        .status("DEGRADED")
                        .errorRatePercent(4.8D)
                        .p99LatencyMs(5420)
                        .incidentNote("华东区支付回调通道出现间歇性超时抖动（ERR_PAY_50402）")
                        .updatedAt(now)
                        .build(),
                McpServicesHealthVO.ServiceHealthItem.builder()
                        .serviceName("auth-service")
                        .status("HEALTHY")
                        .errorRatePercent(0.05D)
                        .p99LatencyMs(42)
                        .incidentNote(null)
                        .updatedAt(now)
                        .build(),
                McpServicesHealthVO.ServiceHealthItem.builder()
                        .serviceName("api-gateway")
                        .status("HEALTHY")
                        .errorRatePercent(0.12D)
                        .p99LatencyMs(68)
                        .incidentNote(null)
                        .updatedAt(now)
                        .build(),
                McpServicesHealthVO.ServiceHealthItem.builder()
                        .serviceName("infra-deploy-plane")
                        .status("HEALTHY")
                        .errorRatePercent(0.02D)
                        .p99LatencyMs(115)
                        .incidentNote(null)
                        .updatedAt(now)
                        .build());

        if (serviceName == null || serviceName.isBlank()) {
            return McpServicesHealthVO.builder().services(snapshot).build();
        }
        String target = serviceName.trim().toLowerCase();
        List<McpServicesHealthVO.ServiceHealthItem> filtered = snapshot.stream()
                .filter(s -> s.getServiceName().toLowerCase().contains(target))
                .toList();
        return McpServicesHealthVO.builder().services(filtered).build();
    }
}
