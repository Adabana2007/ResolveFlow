package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

/** 暴露给 Python FastMCP 工具的客户近期只读工单列表响应。 */
@Getter
@Builder
public class McpCustomerTicketsVO {

    private final Long customerId;
    private final List<TicketItem> tickets;

    @Getter
    @Builder
    public static class TicketItem {
        private final Long ticketId;
        private final String ticketNo;
        private final String title;
        private final String status;
        private final String priority;
        private final String skillGroupCode;
        private final OffsetDateTime createTime;
    }
}
