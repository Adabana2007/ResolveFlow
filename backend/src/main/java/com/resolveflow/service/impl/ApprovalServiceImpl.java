package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AclContext;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.common.tx.AfterCommitExecutor;
import com.resolveflow.domain.enums.CommentVisibilityEnum;
import com.resolveflow.domain.enums.TicketPriorityEnum;
import com.resolveflow.domain.enums.TicketStatusEnum;
import com.resolveflow.manager.AiGatewayManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.ApprovalTicketMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TicketCommentMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.dto.AiApprovalResumeRequestDTO;
import com.resolveflow.model.dto.AiApprovalResumeResponseDTO;
import com.resolveflow.model.dto.CreateApprovalDTO;
import com.resolveflow.model.dto.DecideApprovalDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.ApprovalTicketDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TicketCommentDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import com.resolveflow.model.vo.ApprovalTicketVO;
import com.resolveflow.service.ApprovalService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 高危动作审批服务实现：乐观锁条件更新防连点重入 + 事务提交后回调 Python Command(resume)。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApprovalServiceImpl implements ApprovalService {

    private static final Set<String> VALID_DECISIONS = Set.of("APPROVED", "REJECTED");
    private static final Set<String> VALID_ACTIONS = Set.of("ESCALATE_P0", "COMPENSATION", "BATCH_CLOSE");

    private final ApprovalTicketMapper approvalTicketMapper;
    private final TicketMapper ticketMapper;
    private final SysUserMapper sysUserMapper;
    private final TicketCommentMapper ticketCommentMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final AfterCommitExecutor afterCommitExecutor;
    private final AiGatewayManager aiGatewayManager;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public List<ApprovalTicketVO> listApprovals(String status) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        LambdaQueryWrapper<ApprovalTicketDO> wrapper = new LambdaQueryWrapper<ApprovalTicketDO>()
                .select(
                        ApprovalTicketDO::getId,
                        ApprovalTicketDO::getTicketId,
                        ApprovalTicketDO::getActionType,
                        ApprovalTicketDO::getActionPayload,
                        ApprovalTicketDO::getLanggraphThreadId,
                        ApprovalTicketDO::getStatus,
                        ApprovalTicketDO::getRequesterId,
                        ApprovalTicketDO::getApproverId,
                        ApprovalTicketDO::getDecisionComment,
                        ApprovalTicketDO::getDecidedTime,
                        ApprovalTicketDO::getVersion,
                        ApprovalTicketDO::getCreateTime)
                .eq(ApprovalTicketDO::getTenantId, currentUser.tenantId())
                .orderByDesc(ApprovalTicketDO::getCreateTime);
        if (status != null && !status.isBlank()) {
            wrapper.eq(ApprovalTicketDO::getStatus, status.trim().toUpperCase());
        }
        List<ApprovalTicketDO> rows = approvalTicketMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Set<Long> ticketIds = rows.stream()
                .map(ApprovalTicketDO::getTicketId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<Long> userIds = new HashSet<>();
        for (ApprovalTicketDO row : rows) {
            if (row.getRequesterId() != null) {
                userIds.add(row.getRequesterId());
            }
            if (row.getApproverId() != null) {
                userIds.add(row.getApproverId());
            }
        }
        Map<Long, TicketDO> ticketMap = ticketIds.isEmpty()
                ? Map.of()
                : ticketMapper.selectList(new LambdaQueryWrapper<TicketDO>()
                                .select(TicketDO::getId, TicketDO::getTicketNo, TicketDO::getTitle)
                                .eq(TicketDO::getTenantId, currentUser.tenantId())
                                .in(TicketDO::getId, ticketIds))
                        .stream()
                        .collect(Collectors.toMap(TicketDO::getId, t -> t, (a, b) -> a));
        Map<Long, String> userNameMap = loadUserNames(currentUser.tenantId(), userIds);
        return rows.stream()
                .map(row -> toVO(row, ticketMap.get(row.getTicketId()), userNameMap))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalTicketVO createManualApproval(CreateApprovalDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        String actionType = dto.getActionType().trim().toUpperCase();
        if (!VALID_ACTIONS.contains(actionType)) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid actionType: " + dto.getActionType());
        }

        TicketDO ticket = ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                .select(TicketDO::getId, TicketDO::getTenantId, TicketDO::getTicketNo, TicketDO::getTitle,
                        TicketDO::getStatus, TicketDO::getVersion)
                .eq(TicketDO::getId, dto.getTicketId())
                .eq(TicketDO::getTenantId, currentUser.tenantId()));
        if (ticket == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "工单不存在");
        }
        if ("CLOSED".equals(ticket.getStatus())) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "已关闭工单无法发起审批");
        }

        Map<String, Object> payloadMap = new LinkedHashMap<>();
        payloadMap.put("reason", dto.getReason().trim());
        if (dto.getTargetPriority() != null && !dto.getTargetPriority().isBlank()) {
            payloadMap.put("targetPriority", dto.getTargetPriority().trim().toUpperCase());
        } else if ("ESCALATE_P0".equals(actionType)) {
            payloadMap.put("targetPriority", "P0");
        }
        if (dto.getAffectedOrders() != null) {
            payloadMap.put("affectedOrders", dto.getAffectedOrders());
        }
        if (dto.getAmount() != null && !dto.getAmount().isBlank()) {
            payloadMap.put("amount", dto.getAmount().trim());
        }

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payloadMap);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize approval payload", ex);
        }

        ApprovalTicketDO approval = new ApprovalTicketDO();
        approval.setTenantId(currentUser.tenantId());
        approval.setTicketId(ticket.getId());
        approval.setActionType(actionType);
        approval.setActionPayload(payloadJson);
        approval.setLanggraphThreadId("manual-" + ticket.getId() + "-" + UUID.randomUUID().toString().substring(0, 8));
        approval.setStatus("PENDING");
        approval.setRequesterId(currentUser.userId());
        approval.setVersion(0);
        approvalTicketMapper.insert(approval);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (TicketStatusEnum.IN_PROGRESS.name().equals(ticket.getStatus())) {
            ticketMapper.transitionStatusOptimistically(
                    ticket.getId(),
                    currentUser.tenantId(),
                    TicketStatusEnum.IN_PROGRESS.name(),
                    TicketStatusEnum.WAITING_APPROVAL.name(),
                    ticket.getVersion(),
                    null,
                    null,
                    false,
                    now);
        }

        TicketEventLogDO logRow = new TicketEventLogDO();
        logRow.setTenantId(currentUser.tenantId());
        logRow.setTicketId(ticket.getId());
        logRow.setEventType("APPROVAL_CREATED");
        logRow.setFromStatus(ticket.getStatus());
        logRow.setToStatus(TicketStatusEnum.WAITING_APPROVAL.name());
        logRow.setOperatorId(currentUser.userId());
        logRow.setOperatorType("USER");
        logRow.setDetailPayload("{\"approvalId\":" + approval.getId() + ",\"actionType\":\"" + actionType + "\"}");
        logRow.setTraceId(MDC.get("traceId"));
        ticketEventLogMapper.insert(logRow);

        return toVO(approval);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalTicketVO decideApproval(Long approvalId, DecideApprovalDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        String decision = dto.getDecision().trim().toUpperCase();
        if (!VALID_DECISIONS.contains(decision)) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "decision must be APPROVED or REJECTED");
        }

        ApprovalTicketDO approval = approvalTicketMapper.selectOne(new LambdaQueryWrapper<ApprovalTicketDO>()
                .select(
                        ApprovalTicketDO::getId,
                        ApprovalTicketDO::getTenantId,
                        ApprovalTicketDO::getTicketId,
                        ApprovalTicketDO::getActionType,
                        ApprovalTicketDO::getActionPayload,
                        ApprovalTicketDO::getLanggraphThreadId,
                        ApprovalTicketDO::getStatus,
                        ApprovalTicketDO::getRequesterId,
                        ApprovalTicketDO::getVersion,
                        ApprovalTicketDO::getCreateTime)
                .eq(ApprovalTicketDO::getId, approvalId)
                .eq(ApprovalTicketDO::getTenantId, currentUser.tenantId()));
        if (approval == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "Approval ticket not found: id=" + approvalId);
        }
        if (!"PENDING".equals(approval.getStatus())) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Approval already decided: status=" + approval.getStatus(),
                    "该审批单已处理，不能重复审批");
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        // 乐观锁条件更新防连点重入：保证同一 langgraph_thread_id 严格只回调一次 Command(resume)。
        int updated = approvalTicketMapper.decideApprovalOptimistically(
                approval.getId(),
                currentUser.tenantId(),
                decision,
                currentUser.userId(),
                dto.getDecisionComment(),
                approval.getVersion(),
                now);
        if (updated != 1) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Concurrent approval decision conflict: approvalId=" + approvalId,
                    "审批单已被他人并发处理，请刷新页面");
        }

        TicketDO ticket = ticketMapper.selectById(approval.getTicketId());
        if (ticket != null && currentUser.tenantId().equals(ticket.getTenantId())) {
            if (TicketStatusEnum.WAITING_APPROVAL.name().equals(ticket.getStatus())) {
                ticketMapper.transitionStatusOptimistically(
                        ticket.getId(),
                        currentUser.tenantId(),
                        TicketStatusEnum.WAITING_APPROVAL.name(),
                        TicketStatusEnum.IN_PROGRESS.name(),
                        ticket.getVersion(),
                        null,
                        null,
                        false,
                        now);
            }
            if ("APPROVED".equals(decision) && "ESCALATE_P0".equals(approval.getActionType())) {
                ticketMapper.update(null, new LambdaUpdateWrapper<TicketDO>()
                        .eq(TicketDO::getId, ticket.getId())
                        .eq(TicketDO::getTenantId, currentUser.tenantId())
                        .set(TicketDO::getPriority, TicketPriorityEnum.P0.name())
                        .set(TicketDO::getUpdateTime, now));
            }
        }

        String traceId = MDC.get("traceId");
        TicketEventLogDO decidedLog = new TicketEventLogDO();
        decidedLog.setTenantId(currentUser.tenantId());
        decidedLog.setTicketId(approval.getTicketId());
        decidedLog.setEventType("APPROVAL_DECIDED");
        decidedLog.setFromStatus(TicketStatusEnum.WAITING_APPROVAL.name());
        decidedLog.setToStatus(TicketStatusEnum.IN_PROGRESS.name());
        decidedLog.setOperatorId(currentUser.userId());
        decidedLog.setOperatorType("USER");
        decidedLog.setDetailPayload("{\"approvalId\":" + approval.getId()
                + ",\"decision\":\"" + decision + "\",\"actionType\":\"" + approval.getActionType() + "\"}");
        decidedLog.setTraceId(traceId);
        ticketEventLogMapper.insert(decidedLog);

        // 手动发起的业务审批（manual- 前缀）无挂起的 LangGraph 线程，仅 AI 挂起线程需要 AfterCommit 回调恢复。
        if (approval.getLanggraphThreadId() != null && !approval.getLanggraphThreadId().startsWith("manual-")) {
            AiApprovalResumeRequestDTO resumeReq = AiApprovalResumeRequestDTO.builder()
                    .approvalTicketId(approval.getId())
                    .decision(decision)
                    .approverId(currentUser.userId())
                    .decisionComment(dto.getDecisionComment())
                    .aclContext(AclContext.fromAuthUser(currentUser))
                    .build();
            afterCommitExecutor.runAfterCommit(
                    "resume-langgraph-" + approval.getLanggraphThreadId(),
                    () -> resumeWorkflowAndRecord(approval, resumeReq, currentUser, traceId));
        }

        ApprovalTicketDO refreshed = approvalTicketMapper.selectById(approval.getId());
        return toVO(refreshed);
    }

    private void resumeWorkflowAndRecord(
            ApprovalTicketDO approval,
            AiApprovalResumeRequestDTO resumeReq,
            AuthUser approver,
            String inheritedTraceId) {
        AiGatewayManager.ResumeCallOutcome outcome = aiGatewayManager.resumeApproval(
                approval.getLanggraphThreadId(),
                resumeReq,
                inheritedTraceId);

        transactionTemplate.executeWithoutResult(status -> {
            if (outcome.succeeded() && outcome.response() != null) {
                AiApprovalResumeResponseDTO resp = outcome.response();
                TicketCommentDO comment = new TicketCommentDO();
                comment.setTenantId(approver.tenantId());
                comment.setTicketId(approval.getTicketId());
                comment.setAuthorId(approver.userId());
                comment.setVisibility(CommentVisibilityEnum.INTERNAL.name());
                comment.setContent("[HITL 审批恢复结论]\n" + resp.getFinalDiagnosis());
                ticketCommentMapper.insert(comment);

                TicketEventLogDO resumedLog = new TicketEventLogDO();
                resumedLog.setTenantId(approver.tenantId());
                resumedLog.setTicketId(approval.getTicketId());
                resumedLog.setEventType("APPROVAL_WORKFLOW_RESUMED");
                resumedLog.setFromStatus(TicketStatusEnum.IN_PROGRESS.name());
                resumedLog.setToStatus(TicketStatusEnum.IN_PROGRESS.name());
                resumedLog.setOperatorId(approver.userId());
                resumedLog.setOperatorType("AI");
                resumedLog.setDetailPayload("{\"threadId\":\"" + approval.getLanggraphThreadId()
                        + "\",\"resumeStatus\":\"" + resp.getStatus() + "\"}");
                resumedLog.setTraceId(outcome.traceId());
                ticketEventLogMapper.insert(resumedLog);
            }

            AiCallLogDO callLog = new AiCallLogDO();
            callLog.setTenantId(approver.tenantId());
            callLog.setTicketId(approval.getTicketId());
            callLog.setUserId(approver.userId());
            callLog.setTraceId(outcome.traceId());
            callLog.setScene("DIAGNOSE");
            callLog.setModelName(outcome.response() != null && outcome.response().getMeta() != null
                    ? outcome.response().getMeta().getModelName()
                    : "langgraph-resume");
            callLog.setPromptTokens(0);
            callLog.setCompletionTokens(0);
            callLog.setTotalTokens(0);
            callLog.setLatencyMs(outcome.latencyMs());
            callLog.setStatus(outcome.succeeded() ? "SUCCESS" : "FAILED");
            callLog.setErrorCode(outcome.errorCode());
            aiCallLogMapper.insert(callLog);
        });
    }

    private ApprovalTicketVO toVO(ApprovalTicketDO entity) {
        TicketDO ticket = entity.getTicketId() == null
                ? null
                : ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                        .select(TicketDO::getId, TicketDO::getTicketNo, TicketDO::getTitle)
                        .eq(TicketDO::getId, entity.getTicketId()));
        Set<Long> userIds = new HashSet<>();
        if (entity.getRequesterId() != null) {
            userIds.add(entity.getRequesterId());
        }
        if (entity.getApproverId() != null) {
            userIds.add(entity.getApproverId());
        }
        Map<Long, String> userNames = entity.getTenantId() == null
                ? Map.of()
                : loadUserNames(entity.getTenantId(), userIds);
        return toVO(entity, ticket, userNames);
    }

    private ApprovalTicketVO toVO(ApprovalTicketDO entity, TicketDO ticket, Map<Long, String> userNames) {
        return ApprovalTicketVO.builder()
                .id(entity.getId())
                .ticketId(entity.getTicketId())
                .ticketNo(ticket != null ? ticket.getTicketNo() : null)
                .ticketTitle(ticket != null ? ticket.getTitle() : null)
                .actionType(entity.getActionType())
                .actionPayload(entity.getActionPayload())
                .langgraphThreadId(entity.getLanggraphThreadId())
                .status(entity.getStatus())
                .requesterId(entity.getRequesterId())
                .requesterName(entity.getRequesterId() == null ? null : userNames.get(entity.getRequesterId()))
                .approverId(entity.getApproverId())
                .approverName(entity.getApproverId() == null ? null : userNames.get(entity.getApproverId()))
                .decisionComment(entity.getDecisionComment())
                .decidedTime(entity.getDecidedTime())
                .version(entity.getVersion())
                .createTime(entity.getCreateTime())
                .build();
    }

    private Map<Long, String> loadUserNames(Long tenantId, Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        List<SysUserDO> users = sysUserMapper.selectList(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId, SysUserDO::getDisplayName, SysUserDO::getUsername)
                .eq(SysUserDO::getTenantId, tenantId)
                .in(SysUserDO::getId, userIds));
        return users == null
                ? Map.of()
                : users.stream().collect(Collectors.toMap(
                        SysUserDO::getId,
                        u -> u.getDisplayName() != null && !u.getDisplayName().isBlank()
                                ? u.getDisplayName()
                                : u.getUsername(),
                        (a, b) -> a));
    }
}
