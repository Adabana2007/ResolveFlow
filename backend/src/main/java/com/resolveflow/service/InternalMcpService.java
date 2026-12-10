package com.resolveflow.service;

import com.resolveflow.model.vo.McpCustomerAccountVO;
import com.resolveflow.model.vo.McpCustomerTicketsVO;
import com.resolveflow.model.vo.McpServicesHealthVO;

/** 专供 Python FastMCP 工具调用的只读业务查询服务接口（严禁任何写操作）。 */
public interface InternalMcpService {

    /** 只读查询租户内指定客户近期历史工单。 */
    McpCustomerTicketsVO getCustomerTickets(Long tenantId, Long customerId, int limit);

    /** 只读查询租户内指定客户的脱敏账号等级与活跃工单数。 */
    McpCustomerAccountVO getCustomerAccount(Long tenantId, Long customerId);

    /** 只读查询平台核心服务健康度列表。 */
    McpServicesHealthVO getServicesHealth(String serviceName);
}
