package com.resolveflow.model.vo;

import lombok.Builder;
import lombok.Getter;

/** 暴露给 Python FastMCP 工具的客户账号只读脱敏信息。 */
@Getter
@Builder
public class McpCustomerAccountVO {

    private final Long customerId;
    private final String displayName;
    private final String customerTier;
    private final String status;
    private final int openTicketCount;
}
