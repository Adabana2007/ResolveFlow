package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.ApprovalTicketMapper;
import com.resolveflow.mapper.KbArticleMapper;
import com.resolveflow.mapper.KbDraftMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.ApprovalTicketDO;
import com.resolveflow.model.entity.KbArticleDO;
import com.resolveflow.model.entity.KbDraftDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.vo.DashboardOverviewVO;
import com.resolveflow.service.DashboardService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** SLA 指标、知识库演进与 AI Token 成本看板聚合实现（严格按租户隔离）。 */
@Service
@RequiredArgsConstructor
public class DashboardServiceImpl implements DashboardService {

    private static final int DEFAULT_DAILY_QUOTA = 500_000;
    private static final int RECENT_CALL_LIMIT = 15;
    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    private final TicketMapper ticketMapper;
    private final KbArticleMapper kbArticleMapper;
    private final KbDraftMapper kbDraftMapper;
    private final ApprovalTicketMapper approvalTicketMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final TenantMapper tenantMapper;
    private final ResolveFlowProperties properties;

    @Override
    public DashboardOverviewVO getOverview() {
        AuthUser user = UserContextHolder.requireCurrentUser();
        Long tenantId = user.tenantId();

        List<TicketDO> tickets = ticketMapper.selectList(new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getStatus,
                        TicketDO::getPriority,
                        TicketDO::getSlaEscalated,
                        TicketDO::getSatisfactionScore)
                .eq(TicketDO::getTenantId, tenantId));
        List<TicketDO> safeTickets = tickets == null ? List.of() : tickets;

        long totalTickets = safeTickets.size();
        long resolvedOrClosed = safeTickets.stream()
                .filter(t -> "RESOLVED".equals(t.getStatus()) || "CLOSED".equals(t.getStatus()))
                .count();
        long openTickets = totalTickets - resolvedOrClosed;
        long slaEscalated = safeTickets.stream()
                .filter(t -> Boolean.TRUE.equals(t.getSlaEscalated()))
                .count();
        BigDecimal slaComplianceRate = computeRate(totalTickets - slaEscalated, totalTickets);

        List<Integer> scores = safeTickets.stream()
                .map(TicketDO::getSatisfactionScore)
                .filter(s -> s != null && s >= 1 && s <= 5)
                .toList();
        long ratedTicketCount = scores.size();
        BigDecimal avgSatisfactionScore = ratedTicketCount == 0L
                ? null
                : BigDecimal.valueOf(scores.stream().mapToInt(Integer::intValue).sum())
                        .divide(BigDecimal.valueOf(ratedTicketCount), 2, RoundingMode.HALF_UP);

        Map<String, Long> ticketsByStatus = safeTickets.stream()
                .filter(t -> t.getStatus() != null)
                .collect(Collectors.groupingBy(TicketDO::getStatus, LinkedHashMap::new, Collectors.counting()));
        Map<String, Long> ticketsByPriority = safeTickets.stream()
                .filter(t -> t.getPriority() != null)
                .collect(Collectors.groupingBy(TicketDO::getPriority, LinkedHashMap::new, Collectors.counting()));

        Long activeKbCount = kbArticleMapper.selectCount(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getTenantId, tenantId)
                .eq(KbArticleDO::getStatus, "ACTIVE"));
        Long pendingDraftCount = kbDraftMapper.selectCount(new LambdaQueryWrapper<KbDraftDO>()
                .eq(KbDraftDO::getTenantId, tenantId)
                .eq(KbDraftDO::getReviewStatus, "PENDING"));
        Long publishedDraftCount = kbDraftMapper.selectCount(new LambdaQueryWrapper<KbDraftDO>()
                .eq(KbDraftDO::getTenantId, tenantId)
                .eq(KbDraftDO::getReviewStatus, "PUBLISHED"));
        Long pendingApprovalCount = approvalTicketMapper.selectCount(new LambdaQueryWrapper<ApprovalTicketDO>()
                .eq(ApprovalTicketDO::getTenantId, tenantId)
                .eq(ApprovalTicketDO::getStatus, "PENDING"));

        TenantDO tenant = tenantMapper.selectOne(new LambdaQueryWrapper<TenantDO>()
                .select(TenantDO::getDailyTokenQuota)
                .eq(TenantDO::getId, tenantId));
        int dailyQuota = tenant != null && tenant.getDailyTokenQuota() != null
                ? tenant.getDailyTokenQuota()
                : DEFAULT_DAILY_QUOTA;

        List<AiCallLogDO> aiLogs = aiCallLogMapper.selectList(new LambdaQueryWrapper<AiCallLogDO>()
                .select(
                        AiCallLogDO::getId,
                        AiCallLogDO::getTicketId,
                        AiCallLogDO::getTraceId,
                        AiCallLogDO::getScene,
                        AiCallLogDO::getModelName,
                        AiCallLogDO::getPromptTokens,
                        AiCallLogDO::getCompletionTokens,
                        AiCallLogDO::getTotalTokens,
                        AiCallLogDO::getLatencyMs,
                        AiCallLogDO::getStatus,
                        AiCallLogDO::getErrorCode,
                        AiCallLogDO::getCreateTime)
                .eq(AiCallLogDO::getTenantId, tenantId)
                .orderByDesc(AiCallLogDO::getCreateTime));
        List<AiCallLogDO> safeLogs = aiLogs == null ? List.of() : aiLogs;

        // 统一按 UTC 自然日起点统计当日配额消耗，与 RateLimitQuotaManager 的 Redis 键口径保持一致。
        OffsetDateTime utcStartOfDay = LocalDate.now(ZoneOffset.UTC).atStartOfDay().atOffset(ZoneOffset.UTC);
        long todayTokensUsed = 0L;
        long totalTokensUsed = 0L;
        long successCalls = 0L;
        long totalLatencyMs = 0L;
        for (AiCallLogDO row : safeLogs) {
            int tokens = row.getTotalTokens() == null ? 0 : row.getTotalTokens();
            totalTokensUsed += tokens;
            if (row.getCreateTime() != null && !row.getCreateTime().isBefore(utcStartOfDay)) {
                todayTokensUsed += tokens;
            }
            if ("SUCCESS".equals(row.getStatus())) {
                successCalls++;
            }
            totalLatencyMs += row.getLatencyMs() == null ? 0 : row.getLatencyMs();
        }

        long totalAiCalls = safeLogs.size();
        int avgLatencyMs = totalAiCalls == 0 ? 0 : (int) Math.round((double) totalLatencyMs / totalAiCalls);
        BigDecimal aiSuccessRate = computeRate(successCalls, totalAiCalls);

        String langfuseBase = normalizeBaseUrl(properties.getObservability().getLangfuseBaseUrl());
        List<DashboardOverviewVO.SceneMetricVO> sceneMetrics = buildSceneBreakdown(safeLogs);
        List<DashboardOverviewVO.RecentAiCallVO> recentCalls = safeLogs.stream()
                .limit(RECENT_CALL_LIMIT)
                .map(row -> DashboardOverviewVO.RecentAiCallVO.builder()
                        .id(row.getId())
                        .ticketId(row.getTicketId())
                        .traceId(row.getTraceId())
                        .scene(row.getScene())
                        .modelName(row.getModelName())
                        .promptTokens(row.getPromptTokens())
                        .completionTokens(row.getCompletionTokens())
                        .totalTokens(row.getTotalTokens())
                        .latencyMs(row.getLatencyMs())
                        .status(row.getStatus())
                        .errorCode(row.getErrorCode())
                        .createTime(row.getCreateTime())
                        .langfuseTraceUrl(buildTraceUrl(langfuseBase, row.getTraceId()))
                        .build())
                .toList();

        return DashboardOverviewVO.builder()
                .totalTickets(totalTickets)
                .openTickets(openTickets)
                .resolvedOrClosedTickets(resolvedOrClosed)
                .slaEscalatedTickets(slaEscalated)
                .slaComplianceRate(slaComplianceRate)
                .ratedTicketCount(ratedTicketCount)
                .avgSatisfactionScore(avgSatisfactionScore)
                .ticketsByStatus(ticketsByStatus)
                .ticketsByPriority(ticketsByPriority)
                .activeKbArticles(activeKbCount == null ? 0L : activeKbCount)
                .pendingKbDrafts(pendingDraftCount == null ? 0L : pendingDraftCount)
                .publishedKbDrafts(publishedDraftCount == null ? 0L : publishedDraftCount)
                .pendingApprovals(pendingApprovalCount == null ? 0L : pendingApprovalCount)
                .dailyTokenQuota(dailyQuota)
                .todayTokensUsed(todayTokensUsed)
                .totalTokensUsed(totalTokensUsed)
                .totalAiCalls(totalAiCalls)
                .aiSuccessRate(aiSuccessRate)
                .avgLatencyMs(avgLatencyMs)
                .langfuseBaseUrl(langfuseBase)
                .aiSceneBreakdown(sceneMetrics)
                .recentAiCalls(recentCalls)
                .build();
    }

    private List<DashboardOverviewVO.SceneMetricVO> buildSceneBreakdown(List<AiCallLogDO> logs) {
        if (logs.isEmpty()) {
            return List.of();
        }
        Map<String, List<AiCallLogDO>> grouped = logs.stream()
                .filter(l -> l.getScene() != null)
                .collect(Collectors.groupingBy(AiCallLogDO::getScene));

        List<DashboardOverviewVO.SceneMetricVO> result = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<AiCallLogDO>> entry : grouped.entrySet()) {
            List<AiCallLogDO> rows = entry.getValue();
            long count = rows.size();
            long success = rows.stream().filter(r -> "SUCCESS".equals(r.getStatus())).count();
            long tokens = rows.stream().mapToLong(r -> r.getTotalTokens() == null ? 0 : r.getTotalTokens()).sum();
            long latencySum = rows.stream().mapToLong(r -> r.getLatencyMs() == null ? 0 : r.getLatencyMs()).sum();
            int avgLat = count == 0 ? 0 : (int) Math.round((double) latencySum / count);
            result.add(DashboardOverviewVO.SceneMetricVO.builder()
                    .scene(entry.getKey())
                    .callCount(count)
                    .successCount(success)
                    .degradedOrFailedCount(count - success)
                    .totalTokens(tokens)
                    .avgLatencyMs(avgLat)
                    .build());
        }
        result.sort(Comparator.comparing(DashboardOverviewVO.SceneMetricVO::getScene));
        return result;
    }

    private BigDecimal computeRate(long numerator, long denominator) {
        if (denominator <= 0L) {
            return ONE_HUNDRED.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(numerator)
                .multiply(ONE_HUNDRED)
                .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
    }

    private String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return "http://localhost:3000";
        }
        String trimmed = raw.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private String buildTraceUrl(String baseUrl, String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return baseUrl;
        }
        return baseUrl + "/traces?search=" + traceId;
    }
}
