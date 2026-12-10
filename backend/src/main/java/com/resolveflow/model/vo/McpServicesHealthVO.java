package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

/** 暴露给 Python FastMCP 工具的平台核心服务健康指标响应。 */
@Getter
@Builder
public class McpServicesHealthVO {

    private final List<ServiceHealthItem> services;

    @Getter
    @Builder
    public static class ServiceHealthItem {
        private final String serviceName;
        private final String status;
        private final double errorRatePercent;
        private final int p99LatencyMs;
        private final String incidentNote;
        private final OffsetDateTime updatedAt;
    }
}
