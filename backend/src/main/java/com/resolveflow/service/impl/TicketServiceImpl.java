package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.api.PageResponse;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.common.tx.AfterCommitExecutor;
import com.resolveflow.common.util.TicketNoGenerator;
import com.resolveflow.domain.enums.CommentVisibilityEnum;
import com.resolveflow.domain.enums.TicketPriorityEnum;
import com.resolveflow.domain.enums.TicketStatusEnum;
import com.resolveflow.domain.sla.SlaPolicyCalculator;
import com.resolveflow.domain.statemachine.TicketStateMachine;
import com.resolveflow.manager.OutboxManager;
import com.resolveflow.manager.TicketLockManager;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TicketCommentMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.messaging.OutboxRelayScheduler;
import com.resolveflow.model.dto.CreateCommentDTO;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.RateTicketDTO;
import com.resolveflow.model.dto.ReassignTicketDTO;
import com.resolveflow.model.dto.TransitionTicketDTO;
import com.resolveflow.model.dto.UpdateTicketPriorityDTO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TicketCommentDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import com.resolveflow.model.query.TicketPageQuery;
import com.resolveflow.model.vo.TicketCommentVO;
import com.resolveflow.model.vo.TicketDetailVO;
import com.resolveflow.model.vo.TicketEventLogVO;
import com.resolveflow.model.vo.TicketSummaryVO;
import com.resolveflow.service.TicketService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 工单核心业务实现，承载状态机校验、分布式锁+乐观锁抢单及 Outbox 事务编排。 */
@Slf4j
@Service
public class TicketServiceImpl implements TicketService {

    private final TicketMapper ticketMapper;
    private final TicketCommentMapper ticketCommentMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final SkillGroupMapper skillGroupMapper;
    private final SysUserMapper sysUserMapper;
    private final TicketLockManager ticketLockManager;
    private final OutboxManager outboxManager;
    private final OutboxRelayScheduler outboxRelayScheduler;
    private final AfterCommitExecutor afterCommitExecutor;
    private final TransactionTemplate transactionTemplate;
    private final ExecutorService afterCommitCallbackExecutor;

    public TicketServiceImpl(
            TicketMapper ticketMapper,
            TicketCommentMapper ticketCommentMapper,
            TicketEventLogMapper ticketEventLogMapper,
            SkillGroupMapper skillGroupMapper,
            SysUserMapper sysUserMapper,
            TicketLockManager ticketLockManager,
            OutboxManager outboxManager,
            OutboxRelayScheduler outboxRelayScheduler,
            AfterCommitExecutor afterCommitExecutor,
            TransactionTemplate transactionTemplate,
            @Qualifier("afterCommitCallbackExecutor") ExecutorService afterCommitCallbackExecutor) {
        this.ticketMapper = ticketMapper;
        this.ticketCommentMapper = ticketCommentMapper;
        this.ticketEventLogMapper = ticketEventLogMapper;
        this.skillGroupMapper = skillGroupMapper;
        this.sysUserMapper = sysUserMapper;
        this.ticketLockManager = ticketLockManager;
        this.outboxManager = outboxManager;
        this.outboxRelayScheduler = outboxRelayScheduler;
        this.afterCommitExecutor = afterCommitExecutor;
        this.transactionTemplate = transactionTemplate;
        this.afterCommitCallbackExecutor = afterCommitCallbackExecutor;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TicketDetailVO createTicket(CreateTicketDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        TicketPriorityEnum priority = dto.getPriority() == null || dto.getPriority().isBlank()
                ? TicketPriorityEnum.P2
                : parsePriorityOrBadRequest(dto.getPriority());

        if (dto.getSkillGroupId() != null) {
            assertSkillGroupBelongsToTenant(currentUser.tenantId(), dto.getSkillGroupId());
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        SlaPolicyCalculator.SlaDeadlines deadlines = SlaPolicyCalculator.calculate(priority, now);

        TicketDO ticket = new TicketDO();
        ticket.setTenantId(currentUser.tenantId());
        ticket.setTicketNo(TicketNoGenerator.nextTicketNo());
        ticket.setTitle(dto.getTitle().trim());
        ticket.setDescription(dto.getDescription().trim());
        ticket.setErrorLog(dto.getErrorLog());
        ticket.setCreatorId(currentUser.userId());
        ticket.setSkillGroupId(dto.getSkillGroupId());
        ticket.setStatus(TicketStatusEnum.TRIAGING.name());
        ticket.setPriority(priority.name());
        ticket.setSlaResponseDue(deadlines.responseDue());
        ticket.setSlaResolveDue(deadlines.resolveDue());
        ticket.setSlaEscalated(Boolean.FALSE);
        ticket.setVersion(0);
        ticketMapper.insert(ticket);

        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "TICKET_CREATED",
                TicketStatusEnum.CREATED.name(),
                TicketStatusEnum.TRIAGING.name(),
                currentUser.userId(),
                "USER",
                "{\"priority\":\"" + priority.name() + "\"}");

        // 工单创建与 Outbox 事件必须同事务提交；提交后再异步唤醒中继投递 MQ 避免先发消息后回滚。
        outboxManager.recordTicketEventInCurrentTx(
                currentUser.tenantId(),
                ticket.getId(),
                ticket.getTicketNo(),
                "TICKET_CREATED",
                RabbitMqConstants.ROUTING_KEY_TICKET_CREATED);
        scheduleAsyncOutboxRelay("relay-ticket-created-" + ticket.getId());

        return buildTicketDetail(ticket, currentUser);
    }

    @Override
    public PageResponse<TicketSummaryVO> listTickets(TicketPageQuery query) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        LambdaQueryWrapper<TicketDO> wrapper = new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getId,
                        TicketDO::getTicketNo,
                        TicketDO::getTitle,
                        TicketDO::getStatus,
                        TicketDO::getPriority,
                        TicketDO::getCreatorId,
                        TicketDO::getAssigneeId,
                        TicketDO::getSkillGroupId,
                        TicketDO::getSlaResponseDue,
                        TicketDO::getSlaResolveDue,
                        TicketDO::getSlaEscalated,
                        TicketDO::getVersion,
                        TicketDO::getCreateTime,
                        TicketDO::getUpdateTime)
                .eq(TicketDO::getTenantId, currentUser.tenantId());

        // 客户只能查看本人创建的工单，禁止通过查询参数窥探同租户其他客户单据。
        if ("CUSTOMER".equals(currentUser.role())) {
            wrapper.eq(TicketDO::getCreatorId, currentUser.userId());
        } else {
            if (Boolean.TRUE.equals(query.getMineOnly())) {
                wrapper.eq(TicketDO::getAssigneeId, currentUser.userId());
            } else if (query.getAssigneeId() != null) {
                wrapper.eq(TicketDO::getAssigneeId, query.getAssigneeId());
            }
        }

        if (query.getStatus() != null && !query.getStatus().isBlank()) {
            wrapper.eq(TicketDO::getStatus, parseStatusOrBadRequest(query.getStatus()).name());
        }
        if (query.getPriority() != null && !query.getPriority().isBlank()) {
            wrapper.eq(TicketDO::getPriority, parsePriorityOrBadRequest(query.getPriority()).name());
        }
        if (query.getSkillGroupId() != null) {
            wrapper.eq(TicketDO::getSkillGroupId, query.getSkillGroupId());
        }
        if (query.getKeyword() != null && !query.getKeyword().isBlank()) {
            String kw = query.getKeyword().trim();
            wrapper.and(w -> w.like(TicketDO::getTitle, kw).or().like(TicketDO::getTicketNo, kw));
        }
        wrapper.orderByDesc(TicketDO::getCreateTime);

        Page<TicketDO> page = ticketMapper.selectPage(new Page<>(query.getPageNum(), query.getPageSize()), wrapper);
        List<TicketDO> rows = page.getRecords() == null ? List.of() : page.getRecords();
        Set<Long> userIds = new HashSet<>();
        Set<Long> groupIds = new HashSet<>();
        for (TicketDO row : rows) {
            if (row.getCreatorId() != null) {
                userIds.add(row.getCreatorId());
            }
            if (row.getAssigneeId() != null) {
                userIds.add(row.getAssigneeId());
            }
            if (row.getSkillGroupId() != null) {
                groupIds.add(row.getSkillGroupId());
            }
        }
        Map<Long, SysUserDO> users = loadUsersByIds(currentUser.tenantId(), userIds);
        Map<Long, String> groupNames = loadGroupNamesByIds(currentUser.tenantId(), groupIds);
        List<TicketSummaryVO> records = rows.stream()
                .map(row -> toSummaryVO(row, users, groupNames))
                .toList();
        return new PageResponse<>(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public TicketDetailVO getTicketDetail(Long ticketId) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        TicketDO ticket = requireAccessibleTicket(ticketId, currentUser);
        return buildTicketDetail(ticket, currentUser);
    }

    @Override
    public TicketDetailVO claimTicket(Long ticketId) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        if ("CUSTOMER".equals(currentUser.role())) {
            throw new BusinessException(ErrorCodeEnum.FORBIDDEN, "Customers cannot claim tickets");
        }

        // 分布式锁必须包裹在事务外层：保证数据库事务先 COMMIT 后再释放锁，避免下一个线程读到未提交旧版本号。
        return ticketLockManager.executeWithClaimLock(
                currentUser.tenantId(),
                ticketId,
                () -> transactionTemplate.execute(status -> claimTicketInTx(ticketId, currentUser)));
    }

    private TicketDetailVO claimTicketInTx(Long ticketId, AuthUser currentUser) {
        TicketDO ticket = requireTicketInTenant(ticketId, currentUser.tenantId());
        TicketStatusEnum currentStatus = TicketStatusEnum.fromCode(ticket.getStatus());
        if (currentStatus != TicketStatusEnum.PENDING_CLAIM) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Ticket is not claimable: status=" + currentStatus.name(),
                    "该工单已被抢单或不在待接单状态");
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int updated = ticketMapper.claimTicketOptimistically(
                ticket.getId(),
                currentUser.tenantId(),
                currentUser.userId(),
                ticket.getVersion(),
                now);
        if (updated != 1) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Optimistic lock conflict when claiming ticketId=" + ticketId,
                    "工单已被其他客服抢先接单，请刷新大厅");
        }

        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "TICKET_CLAIMED",
                TicketStatusEnum.PENDING_CLAIM.name(),
                TicketStatusEnum.IN_PROGRESS.name(),
                currentUser.userId(),
                "USER",
                "{\"assigneeId\":" + currentUser.userId() + "}");

        TicketDO refreshed = requireTicketInTenant(ticketId, currentUser.tenantId());
        return buildTicketDetail(refreshed, currentUser);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TicketDetailVO transitionStatus(Long ticketId, TransitionTicketDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        TicketDO ticket = requireAccessibleTicket(ticketId, currentUser);

        TicketStatusEnum fromStatus = TicketStatusEnum.fromCode(ticket.getStatus());
        TicketStatusEnum toStatus = parseStatusOrBadRequest(dto.getTargetStatus());
        try {
            TicketStateMachine.assertTransitionAllowed(fromStatus, toStatus);
        } catch (IllegalStateException ex) {
            throw new BusinessException(
                    ErrorCodeEnum.INVALID_TICKET_TRANSITION,
                    ex.getMessage(),
                    "不允许从 " + fromStatus.name() + " 直接流转到 " + toStatus.name());
        }

        // 客户仅允许对本人已解决工单执行确认关单或重新打开，其他状态流转仅限内部支持团队。
        if ("CUSTOMER".equals(currentUser.role())) {
            boolean customerAllowed = fromStatus == TicketStatusEnum.RESOLVED
                    && (toStatus == TicketStatusEnum.CLOSED || toStatus == TicketStatusEnum.IN_PROGRESS);
            if (!customerAllowed) {
                throw new BusinessException(ErrorCodeEnum.FORBIDDEN, "Customer cannot transition ticket to " + toStatus);
            }
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime resolvedTime = toStatus == TicketStatusEnum.RESOLVED ? now : null;
        OffsetDateTime closedTime = toStatus == TicketStatusEnum.CLOSED ? now : null;
        boolean clearAssignee = fromStatus == TicketStatusEnum.IN_PROGRESS && toStatus == TicketStatusEnum.PENDING_CLAIM;

        int updated = ticketMapper.transitionStatusOptimistically(
                ticket.getId(),
                currentUser.tenantId(),
                fromStatus.name(),
                toStatus.name(),
                ticket.getVersion(),
                resolvedTime,
                closedTime,
                clearAssignee,
                now);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "Ticket modified concurrently: id=" + ticketId);
        }

        String detailJson = dto.getReason() == null ? null : "{\"reason\":" + quoteJson(dto.getReason()) + "}";
        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "STATUS_TRANSITIONED",
                fromStatus.name(),
                toStatus.name(),
                currentUser.userId(),
                "USER",
                detailJson);

        if (toStatus == TicketStatusEnum.CLOSED) {
            // 结单事件与工单 CLOSED 同事务写入 Outbox，确保知识自进化管道可靠触发且仅一次。
            outboxManager.recordTicketEventInCurrentTx(
                    currentUser.tenantId(),
                    ticket.getId(),
                    ticket.getTicketNo(),
                    "TICKET_CLOSED",
                    RabbitMqConstants.ROUTING_KEY_TICKET_CLOSED);
            scheduleAsyncOutboxRelay("relay-ticket-closed-" + ticket.getId());
        }

        TicketDO refreshed = requireTicketInTenant(ticketId, currentUser.tenantId());
        return buildTicketDetail(refreshed, currentUser);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TicketCommentVO addComment(Long ticketId, CreateCommentDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        TicketDO ticket = requireAccessibleTicket(ticketId, currentUser);
        CommentVisibilityEnum visibility = parseVisibilityOrBadRequest(dto.getVisibility());

        if ("CUSTOMER".equals(currentUser.role()) && visibility == CommentVisibilityEnum.INTERNAL) {
            throw new BusinessException(ErrorCodeEnum.FORBIDDEN, "Customers cannot post INTERNAL comments");
        }

        TicketCommentDO comment = new TicketCommentDO();
        comment.setTenantId(currentUser.tenantId());
        comment.setTicketId(ticket.getId());
        comment.setAuthorId(currentUser.userId());
        comment.setVisibility(visibility.name());
        comment.setContent(dto.getContent().trim());
        ticketCommentMapper.insert(comment);

        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "COMMENT_ADDED",
                ticket.getStatus(),
                ticket.getStatus(),
                currentUser.userId(),
                "USER",
                "{\"visibility\":\"" + visibility.name() + "\",\"commentId\":" + comment.getId() + "}");

        return TicketCommentVO.builder()
                .id(comment.getId())
                .authorId(comment.getAuthorId())
                .authorName(currentUser.displayName())
                .authorRole(currentUser.role())
                .visibility(comment.getVisibility())
                .content(comment.getContent())
                .createTime(comment.getCreateTime())
                .build();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TicketDetailVO reassignTicket(Long ticketId, ReassignTicketDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        if (dto.getAssigneeId() == null && dto.getSkillGroupId() == null) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "请至少指定转派负责人或目标业务组");
        }
        TicketDO ticket = requireTicketInTenant(ticketId, currentUser.tenantId());
        if ("CLOSED".equals(ticket.getStatus())) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "已关闭工单无法转派");
        }

        if (dto.getSkillGroupId() != null) {
            assertSkillGroupBelongsToTenant(currentUser.tenantId(), dto.getSkillGroupId());
            ticket.setSkillGroupId(dto.getSkillGroupId());
        }
        if (dto.getAssigneeId() != null) {
            SysUserDO targetUser = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                    .select(SysUserDO::getId, SysUserDO::getRole, SysUserDO::getStatus)
                    .eq(SysUserDO::getId, dto.getAssigneeId())
                    .eq(SysUserDO::getTenantId, currentUser.tenantId()));
            if (targetUser == null || !"ACTIVE".equals(targetUser.getStatus()) || "CUSTOMER".equals(targetUser.getRole())) {
                throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "目标负责人不存在或无权承接工单");
            }
            ticket.setAssigneeId(dto.getAssigneeId());
            if ("PENDING_CLAIM".equals(ticket.getStatus())) {
                ticket.setStatus(TicketStatusEnum.IN_PROGRESS.name());
            }
        }
        int updated = ticketMapper.updateById(ticket);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "工单已被他人更新，请刷新后重试");
        }

        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "TICKET_REASSIGNED",
                ticket.getStatus(),
                ticket.getStatus(),
                currentUser.userId(),
                "USER",
                "{\"assigneeId\":" + ticket.getAssigneeId()
                        + ",\"skillGroupId\":" + ticket.getSkillGroupId()
                        + (dto.getReason() != null && !dto.getReason().isBlank()
                                ? ",\"reason\":" + quoteJson(dto.getReason().trim())
                                : "")
                        + "}");
        return buildTicketDetail(requireTicketInTenant(ticketId, currentUser.tenantId()), currentUser);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TicketDetailVO updatePriority(Long ticketId, UpdateTicketPriorityDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        TicketPriorityEnum targetPriority = parsePriorityOrBadRequest(dto.getPriority());
        TicketDO ticket = requireTicketInTenant(ticketId, currentUser.tenantId());
        if ("CLOSED".equals(ticket.getStatus())) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "已关闭工单无法修改紧急度");
        }

        String oldPriority = ticket.getPriority();
        OffsetDateTime baseTime = ticket.getCreateTime() != null ? ticket.getCreateTime() : OffsetDateTime.now(ZoneOffset.UTC);
        SlaPolicyCalculator.SlaDeadlines deadlines = SlaPolicyCalculator.calculate(targetPriority, baseTime);
        ticket.setPriority(targetPriority.name());
        ticket.setSlaResponseDue(deadlines.responseDue());
        ticket.setSlaResolveDue(deadlines.resolveDue());

        int updated = ticketMapper.updateById(ticket);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "工单已被他人更新，请刷新后重试");
        }

        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "PRIORITY_CHANGED",
                ticket.getStatus(),
                ticket.getStatus(),
                currentUser.userId(),
                "USER",
                "{\"from\":\"" + oldPriority + "\",\"to\":\"" + targetPriority.name() + "\"}");
        return buildTicketDetail(requireTicketInTenant(ticketId, currentUser.tenantId()), currentUser);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TicketDetailVO rateTicket(Long ticketId, RateTicketDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        TicketDO ticket = requireAccessibleTicket(ticketId, currentUser);
        if (!"RESOLVED".equals(ticket.getStatus()) && !"CLOSED".equals(ticket.getStatus())) {
            throw new BusinessException(
                    ErrorCodeEnum.BAD_REQUEST,
                    "Ticket must be resolved or closed before rating",
                    "仅已解决或已关闭的工单可以进行满意度评价");
        }
        if (ticket.getSatisfactionScore() != null) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Ticket already rated",
                    "该工单已完成满意度评价，感谢您的反馈");
        }

        ticket.setSatisfactionScore(dto.getScore());
        ticket.setSatisfactionComment(dto.getComment() != null ? dto.getComment().trim() : null);
        ticket.setRatedTime(OffsetDateTime.now(ZoneOffset.UTC));
        int updated = ticketMapper.updateById(ticket);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "工单评价冲突，请刷新后重试");
        }

        insertEventLog(
                currentUser.tenantId(),
                ticket.getId(),
                "TICKET_RATED",
                ticket.getStatus(),
                ticket.getStatus(),
                currentUser.userId(),
                "USER",
                "{\"score\":" + dto.getScore() + "}");
        return buildTicketDetail(requireTicketInTenant(ticketId, currentUser.tenantId()), currentUser);
    }

    private void scheduleAsyncOutboxRelay(String actionName) {
        afterCommitExecutor.runAfterCommit(actionName, () -> afterCommitCallbackExecutor.execute(() -> {
            try {
                outboxRelayScheduler.relayPendingEvents();
            } catch (Exception ex) {
                // 立即唤醒失败由定时 OutboxRelayScheduler 兜底重试，不中断业务。
                log.warn("Immediate outbox relay failed, scheduled relay will retry: actionName={}", actionName, ex);
            }
        }));
    }

    private TicketDO requireAccessibleTicket(Long ticketId, AuthUser currentUser) {
        TicketDO ticket = requireTicketInTenant(ticketId, currentUser.tenantId());
        if ("CUSTOMER".equals(currentUser.role()) && !Objects.equals(ticket.getCreatorId(), currentUser.userId())) {
            throw new BusinessException(ErrorCodeEnum.FORBIDDEN, "Customer cannot access another user's ticket");
        }
        return ticket;
    }

    private TicketDO requireTicketInTenant(Long ticketId, Long tenantId) {
        TicketDO ticket = ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getId,
                        TicketDO::getTenantId,
                        TicketDO::getTicketNo,
                        TicketDO::getTitle,
                        TicketDO::getDescription,
                        TicketDO::getErrorLog,
                        TicketDO::getCreatorId,
                        TicketDO::getAssigneeId,
                        TicketDO::getSkillGroupId,
                        TicketDO::getStatus,
                        TicketDO::getPriority,
                        TicketDO::getTriagePayload,
                        TicketDO::getSlaResponseDue,
                        TicketDO::getSlaResolveDue,
                        TicketDO::getFirstResponseTime,
                        TicketDO::getResolvedTime,
                        TicketDO::getClosedTime,
                        TicketDO::getSatisfactionScore,
                        TicketDO::getSatisfactionComment,
                        TicketDO::getRatedTime,
                        TicketDO::getSlaEscalated,
                        TicketDO::getVersion,
                        TicketDO::getCreateTime,
                        TicketDO::getUpdateTime)
                .eq(TicketDO::getId, ticketId)
                .eq(TicketDO::getTenantId, tenantId));
        if (ticket == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "Ticket not found: id=" + ticketId);
        }
        return ticket;
    }

    private void assertSkillGroupBelongsToTenant(Long tenantId, Long skillGroupId) {
        SkillGroupDO group = skillGroupMapper.selectOne(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId)
                .eq(SkillGroupDO::getId, skillGroupId)
                .eq(SkillGroupDO::getTenantId, tenantId));
        if (group == null) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Skill group does not exist in tenant: " + skillGroupId);
        }
    }

    private TicketDetailVO buildTicketDetail(TicketDO ticket, AuthUser currentUser) {
        LambdaQueryWrapper<TicketCommentDO> commentQuery = new LambdaQueryWrapper<TicketCommentDO>()
                .select(
                        TicketCommentDO::getId,
                        TicketCommentDO::getAuthorId,
                        TicketCommentDO::getVisibility,
                        TicketCommentDO::getContent,
                        TicketCommentDO::getCreateTime)
                .eq(TicketCommentDO::getTenantId, ticket.getTenantId())
                .eq(TicketCommentDO::getTicketId, ticket.getId())
                .orderByAsc(TicketCommentDO::getCreateTime);
        if ("CUSTOMER".equals(currentUser.role())) {
            // 客户视角强制过滤 INTERNAL 内部排查备注，防止团队内部诊断细节外泄。
            commentQuery.eq(TicketCommentDO::getVisibility, CommentVisibilityEnum.PUBLIC.name());
        }
        List<TicketCommentDO> commentRows = ticketCommentMapper.selectList(commentQuery);
        Set<Long> detailUserIds = new HashSet<>();
        if (ticket.getCreatorId() != null) {
            detailUserIds.add(ticket.getCreatorId());
        }
        if (ticket.getAssigneeId() != null) {
            detailUserIds.add(ticket.getAssigneeId());
        }
        if (commentRows != null) {
            commentRows.stream().map(TicketCommentDO::getAuthorId).filter(Objects::nonNull).forEach(detailUserIds::add);
        }
        Map<Long, SysUserDO> detailUsers = loadUsersByIds(ticket.getTenantId(), detailUserIds);
        Map<Long, String> detailGroupNames = ticket.getSkillGroupId() == null
                ? Map.of()
                : loadGroupNamesByIds(ticket.getTenantId(), Set.of(ticket.getSkillGroupId()));

        List<TicketCommentVO> comments = commentRows == null
                ? List.of()
                : commentRows.stream()
                        .map(c -> {
                            SysUserDO author = detailUsers.get(c.getAuthorId());
                            return TicketCommentVO.builder()
                                    .id(c.getId())
                                    .authorId(c.getAuthorId())
                                    .authorName(resolveUserDisplayName(author, c.getAuthorId()))
                                    .authorRole(author != null ? author.getRole() : null)
                                    .visibility(c.getVisibility())
                                    .content(c.getContent())
                                    .createTime(c.getCreateTime())
                                    .build();
                        })
                        .toList();

        List<TicketEventLogDO> logRows = ticketEventLogMapper.selectList(new LambdaQueryWrapper<TicketEventLogDO>()
                .select(
                        TicketEventLogDO::getId,
                        TicketEventLogDO::getEventType,
                        TicketEventLogDO::getFromStatus,
                        TicketEventLogDO::getToStatus,
                        TicketEventLogDO::getOperatorId,
                        TicketEventLogDO::getOperatorType,
                        TicketEventLogDO::getDetailPayload,
                        TicketEventLogDO::getTraceId,
                        TicketEventLogDO::getCreateTime)
                .eq(TicketEventLogDO::getTenantId, ticket.getTenantId())
                .eq(TicketEventLogDO::getTicketId, ticket.getId())
                .orderByAsc(TicketEventLogDO::getCreateTime));
        List<TicketEventLogVO> eventLogs = logRows == null
                ? List.of()
                : logRows.stream()
                        .map(e -> TicketEventLogVO.builder()
                                .id(e.getId())
                                .eventType(e.getEventType())
                                .fromStatus(e.getFromStatus())
                                .toStatus(e.getToStatus())
                                .operatorId(e.getOperatorId())
                                .operatorType(e.getOperatorType())
                                .detailPayload(e.getDetailPayload())
                                .traceId(e.getTraceId())
                                .createTime(e.getCreateTime())
                                .build())
                        .toList();

        return TicketDetailVO.builder()
                .id(ticket.getId())
                .tenantId(ticket.getTenantId())
                .ticketNo(ticket.getTicketNo())
                .title(ticket.getTitle())
                .description(ticket.getDescription())
                .errorLog(ticket.getErrorLog())
                .creatorId(ticket.getCreatorId())
                .creatorName(resolveUserDisplayName(detailUsers.get(ticket.getCreatorId()), ticket.getCreatorId()))
                .assigneeId(ticket.getAssigneeId())
                .assigneeName(ticket.getAssigneeId() == null
                        ? null
                        : resolveUserDisplayName(detailUsers.get(ticket.getAssigneeId()), ticket.getAssigneeId()))
                .skillGroupId(ticket.getSkillGroupId())
                .skillGroupName(ticket.getSkillGroupId() == null ? null : detailGroupNames.get(ticket.getSkillGroupId()))
                .status(ticket.getStatus())
                .priority(ticket.getPriority())
                .triagePayload(ticket.getTriagePayload())
                .slaResponseDue(ticket.getSlaResponseDue())
                .slaResolveDue(ticket.getSlaResolveDue())
                .firstResponseTime(ticket.getFirstResponseTime())
                .resolvedTime(ticket.getResolvedTime())
                .closedTime(ticket.getClosedTime())
                .satisfactionScore(ticket.getSatisfactionScore())
                .satisfactionComment(ticket.getSatisfactionComment())
                .ratedTime(ticket.getRatedTime())
                .slaEscalated(ticket.getSlaEscalated())
                .version(ticket.getVersion())
                .createTime(ticket.getCreateTime())
                .updateTime(ticket.getUpdateTime())
                .comments(comments)
                .eventLogs(eventLogs)
                .build();
    }

    private TicketSummaryVO toSummaryVO(
            TicketDO ticket,
            Map<Long, SysUserDO> users,
            Map<Long, String> groupNames) {
        return TicketSummaryVO.builder()
                .id(ticket.getId())
                .ticketNo(ticket.getTicketNo())
                .title(ticket.getTitle())
                .status(ticket.getStatus())
                .priority(ticket.getPriority())
                .creatorId(ticket.getCreatorId())
                .creatorName(resolveUserDisplayName(users.get(ticket.getCreatorId()), ticket.getCreatorId()))
                .assigneeId(ticket.getAssigneeId())
                .assigneeName(ticket.getAssigneeId() == null
                        ? null
                        : resolveUserDisplayName(users.get(ticket.getAssigneeId()), ticket.getAssigneeId()))
                .skillGroupId(ticket.getSkillGroupId())
                .skillGroupName(ticket.getSkillGroupId() == null ? null : groupNames.get(ticket.getSkillGroupId()))
                .slaResponseDue(ticket.getSlaResponseDue())
                .slaResolveDue(ticket.getSlaResolveDue())
                .slaEscalated(ticket.getSlaEscalated())
                .version(ticket.getVersion())
                .createTime(ticket.getCreateTime())
                .updateTime(ticket.getUpdateTime())
                .build();
    }

    private Map<Long, SysUserDO> loadUsersByIds(Long tenantId, Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        List<SysUserDO> rows = sysUserMapper.selectList(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId, SysUserDO::getDisplayName, SysUserDO::getUsername, SysUserDO::getRole)
                .eq(SysUserDO::getTenantId, tenantId)
                .in(SysUserDO::getId, userIds));
        return rows == null
                ? Map.of()
                : rows.stream().collect(Collectors.toMap(SysUserDO::getId, u -> u, (a, b) -> a));
    }

    private Map<Long, String> loadGroupNamesByIds(Long tenantId, Set<Long> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return Map.of();
        }
        List<SkillGroupDO> rows = skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId, SkillGroupDO::getGroupName)
                .eq(SkillGroupDO::getTenantId, tenantId)
                .in(SkillGroupDO::getId, groupIds));
        return rows == null
                ? Map.of()
                : rows.stream().collect(Collectors.toMap(SkillGroupDO::getId, SkillGroupDO::getGroupName, (a, b) -> a));
    }

    private String resolveUserDisplayName(SysUserDO user, Long fallbackId) {
        if (user == null) {
            return fallbackId == null ? null : "成员#" + fallbackId;
        }
        return user.getDisplayName() != null && !user.getDisplayName().isBlank()
                ? user.getDisplayName()
                : user.getUsername();
    }

    private void insertEventLog(
            Long tenantId,
            Long ticketId,
            String eventType,
            String fromStatus,
            String toStatus,
            Long operatorId,
            String operatorType,
            String detailPayload) {
        TicketEventLogDO logEntity = new TicketEventLogDO();
        logEntity.setTenantId(tenantId);
        logEntity.setTicketId(ticketId);
        logEntity.setEventType(eventType);
        logEntity.setFromStatus(fromStatus);
        logEntity.setToStatus(toStatus);
        logEntity.setOperatorId(operatorId);
        logEntity.setOperatorType(operatorType);
        logEntity.setDetailPayload(detailPayload);
        logEntity.setTraceId(MDC.get("traceId"));
        ticketEventLogMapper.insert(logEntity);
    }

    private TicketPriorityEnum parsePriorityOrBadRequest(String value) {
        try {
            return TicketPriorityEnum.fromCode(value);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid priority: " + value);
        }
    }

    private TicketStatusEnum parseStatusOrBadRequest(String value) {
        try {
            return TicketStatusEnum.fromCode(value);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid ticket status: " + value);
        }
    }

    private CommentVisibilityEnum parseVisibilityOrBadRequest(String value) {
        try {
            return CommentVisibilityEnum.fromCode(value);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid comment visibility: " + value);
        }
    }

    private String quoteJson(String raw) {
        return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
