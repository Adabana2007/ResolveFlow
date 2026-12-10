package com.resolveflow.model.vo;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Value;

/** SLA 达成率、知识自进化与 AI Token 成本看板聚合视图对象。 */
@Value
@Builder
public class DashboardOverviewVO {

    long totalTickets;
    long openTickets;
    long resolvedOrClosedTickets;
    long slaEscalatedTickets;
    /** SLA 未升级达成率百分比（0.00 - 100.00）。 */
    BigDecimal slaComplianceRate;
    long ratedTicketCount;
    /** 客户结单满意度均值（1.00 - 5.00，暂无评价时为空）。 */
    BigDecimal avgSatisfactionScore;
    Map<String, Long> ticketsByStatus;
    Map<String, Long> ticketsByPriority;

    long activeKbArticles;
    long pendingKbDrafts;
    long publishedKbDrafts;
    long pendingApprovals;

    int dailyTokenQuota;
    long todayTokensUsed;
    long totalTokensUsed;
    long totalAiCalls;
    /** AI 调用成功率百分比（0.00 - 100.00）。 */
    BigDecimal aiSuccessRate;
    int avgLatencyMs;
    String langfuseBaseUrl;

    List<SceneMetricVO> aiSceneBreakdown;
    List<RecentAiCallVO> recentAiCalls;

    @Value
    @Builder
    public static class SceneMetricVO {
        String scene;
        long callCount;
        long successCount;
        long degradedOrFailedCount;
        long totalTokens;
        int avgLatencyMs;
    }

    @Value
    @Builder
    public static class RecentAiCallVO {
        Long id;
        Long ticketId;
        String traceId;
        String scene;
        String modelName;
        Integer promptTokens;
        Integer completionTokens;
        Integer totalTokens;
        Integer latencyMs;
        String status;
        String errorCode;
        OffsetDateTime createTime;
        String langfuseTraceUrl;
    }
}
