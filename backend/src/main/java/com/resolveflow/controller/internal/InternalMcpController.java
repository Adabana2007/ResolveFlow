package com.resolveflow.controller.internal;

import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.constant.SecurityConstants;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.model.vo.McpCustomerAccountVO;
import com.resolveflow.model.vo.McpCustomerTicketsVO;
import com.resolveflow.model.vo.McpServicesHealthVO;
import com.resolveflow.service.InternalMcpService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 仅向 Python FastMCP 只读工具开放的内部数据源端点，契约对齐 ai-internal-openapi.yaml。 */
@RestController
@RequestMapping("/internal/mcp")
@RequiredArgsConstructor
public class InternalMcpController {

    private final InternalMcpService internalMcpService;

    @GetMapping("/customers/{customerId}/tickets")
    public McpCustomerTicketsVO getCustomerTickets(
            @RequestHeader(SecurityConstants.TENANT_ID_HEADER) String tenantIdHeader,
            @PathVariable Long customerId,
            @RequestParam(defaultValue = "5") int limit) {
        return internalMcpService.getCustomerTickets(parseTenantId(tenantIdHeader), customerId, limit);
    }

    @GetMapping("/customers/{customerId}/account")
    public McpCustomerAccountVO getCustomerAccount(
            @RequestHeader(SecurityConstants.TENANT_ID_HEADER) String tenantIdHeader,
            @PathVariable Long customerId) {
        return internalMcpService.getCustomerAccount(parseTenantId(tenantIdHeader), customerId);
    }

    @GetMapping("/services/health")
    public McpServicesHealthVO getServicesHealth(
            @RequestHeader(SecurityConstants.TENANT_ID_HEADER) String tenantIdHeader,
            @RequestParam(required = false) String serviceName) {
        parseTenantId(tenantIdHeader);
        return internalMcpService.getServicesHealth(serviceName);
    }

    private Long parseTenantId(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid X-Tenant-Id header: " + raw);
        }
    }
}
