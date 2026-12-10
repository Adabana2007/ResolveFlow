package com.resolveflow.service;

import com.resolveflow.common.api.PageResponse;
import com.resolveflow.model.dto.CreateCommentDTO;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.RateTicketDTO;
import com.resolveflow.model.dto.ReassignTicketDTO;
import com.resolveflow.model.dto.TransitionTicketDTO;
import com.resolveflow.model.dto.UpdateTicketPriorityDTO;
import com.resolveflow.model.query.TicketPageQuery;
import com.resolveflow.model.vo.TicketCommentVO;
import com.resolveflow.model.vo.TicketDetailVO;
import com.resolveflow.model.vo.TicketSummaryVO;

/** 工单全生命周期核心业务服务接口。 */
public interface TicketService {

    /** 提单落库并在同事务写入 Outbox 分诊事件，提交后触发异步中继。 */
    TicketDetailVO createTicket(CreateTicketDTO dto);

    /** 按租户、角色与筛选条件分页查询工单大厅。 */
    PageResponse<TicketSummaryVO> listTickets(TicketPageQuery query);

    /** 查询单张工单详情，按角色严格过滤内部备注与跨用户越权访问。 */
    TicketDetailVO getTicketDetail(Long ticketId);

    /** 并发抢单：先过 Redisson 辅助锁，再在独立事务内执行 PostgreSQL 乐观锁条件更新。 */
    TicketDetailVO claimTicket(Long ticketId);

    /** 按状态机合法流转工单状态；进入 CLOSED 时同事务写入知识自进化 Outbox 事件。 */
    TicketDetailVO transitionStatus(Long ticketId, TransitionTicketDTO dto);

    /** 添加工单公开回复或内部排查备注，严格校验客户禁止提交 INTERNAL 备注。 */
    TicketCommentVO addComment(Long ticketId, CreateCommentDTO dto);

    /** 转派工单给指定内部成员或跨业务组转交，写入不可篡改审计轨迹。 */
    TicketDetailVO reassignTicket(Long ticketId, ReassignTicketDTO dto);

    /** 调整工单紧急度并重算 SLA 响应/解决时限。 */
    TicketDetailVO updatePriority(Long ticketId, UpdateTicketPriorityDTO dto);

    /** 客户对已解决/已关闭工单提交 1-5 星满意度评价（每单仅可评价一次）。 */
    TicketDetailVO rateTicket(Long ticketId, RateTicketDTO dto);
}
