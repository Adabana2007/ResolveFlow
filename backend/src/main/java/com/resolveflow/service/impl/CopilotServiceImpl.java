package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AclContext;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.domain.enums.TicketStatusEnum;
import com.resolveflow.manager.AiGatewayManager;
import com.resolveflow.manager.RateLimitQuotaManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.ApprovalTicketMapper;
import com.resolveflow.mapper.TicketCommentMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.dto.AiDiagnoseStreamRequestDTO;
import com.resolveflow.model.dto.CopilotDiagnoseRequestDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.ApprovalTicketDO;
import com.resolveflow.model.entity.TicketCommentDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import com.resolveflow.service.CopilotService;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

/** 工单 AI 流式诊断透传服务，集成 Redis Lua 限流/配额、客户端断连止损与 HITL 审批单落库。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CopilotServiceImpl implements CopilotService {

    private static final long SSE_TIMEOUT_MS = 180_000L;
    private static final int DIAGNOSE_RATE_LIMIT_MAX = 20;
    private static final long DIAGNOSE_RATE_WINDOW_MS = 60_000L;

    private final TicketMapper ticketMapper;
    private final TicketCommentMapper ticketCommentMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final ApprovalTicketMapper approvalTicketMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final RateLimitQuotaManager rateLimitQuotaManager;
    private final AiGatewayManager aiGatewayManager;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public SseEmitter streamTicketDiagnosis(Long ticketId, CopilotDiagnoseRequestDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        if ("CUSTOMER".equals(currentUser.role())) {
            throw new BusinessException(ErrorCodeEnum.FORBIDDEN, "Customers cannot invoke agent copilot");
        }

        // 先过滑动窗口限流与租户日 Token 配额，再发起昂贵的 LLM 流式推理。
        rateLimitQuotaManager.assertWithinRateLimit(
                "diagnose:" + currentUser.tenantId() + ":" + currentUser.userId(),
                DIAGNOSE_RATE_LIMIT_MAX,
                DIAGNOSE_RATE_WINDOW_MS);
        rateLimitQuotaManager.assertDailyQuotaAvailable(currentUser.tenantId());

        TicketDO ticket = ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                .select(
                        TicketDO::getId,
                        TicketDO::getTenantId,
                        TicketDO::getTicketNo,
                        TicketDO::getCreatorId,
                        TicketDO::getTitle,
                        TicketDO::getDescription,
                        TicketDO::getErrorLog,
                        TicketDO::getStatus,
                        TicketDO::getPriority,
                        TicketDO::getVersion)
                .eq(TicketDO::getId, ticketId)
                .eq(TicketDO::getTenantId, currentUser.tenantId()));
        if (ticket == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "Ticket not found: id=" + ticketId);
        }

        List<TicketCommentDO> recentComments = ticketCommentMapper.selectList(
                new LambdaQueryWrapper<TicketCommentDO>()
                        .select(
                                TicketCommentDO::getVisibility,
                                TicketCommentDO::getContent,
                                TicketCommentDO::getCreateTime)
                        .eq(TicketCommentDO::getTenantId, currentUser.tenantId())
                        .eq(TicketCommentDO::getTicketId, ticketId)
                        .orderByAsc(TicketCommentDO::getCreateTime)
                        .last("LIMIT 10"));

        List<AiDiagnoseStreamRequestDTO.TicketMessageDTO> commentDtos = recentComments == null
                ? List.of()
                : recentComments.stream()
                        .map(c -> AiDiagnoseStreamRequestDTO.TicketMessageDTO.builder()
                                .authorRole("TEAM_OR_CUSTOMER")
                                .visibility(c.getVisibility())
                                .content(c.getContent())
                                .createTime(c.getCreateTime())
                                .build())
                        .toList();

        AiDiagnoseStreamRequestDTO upstreamReq = AiDiagnoseStreamRequestDTO.builder()
                .threadId(dto != null ? dto.getThreadId() : null)
                .ticketId(ticket.getId())
                .ticketNo(ticket.getTicketNo())
                .customerId(ticket.getCreatorId())
                .title(ticket.getTitle())
                .description(ticket.getDescription())
                .errorLog(ticket.getErrorLog())
                .priority(ticket.getPriority())
                .userQuestion(dto != null ? dto.getUserQuestion() : null)
                .recentComments(commentDtos)
                .aclContext(AclContext.fromAuthUser(currentUser))
                .build();

        String traceId = aiGatewayManager.resolveHexTraceId(null);
        long startedMs = System.currentTimeMillis();
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicReference<Disposable> subscriptionRef = new AtomicReference<>();
        AtomicBoolean completedOrFailed = new AtomicBoolean(false);

        // 客户端断连/停止生成止损：任一回调触发立刻 dispose() 上游 WebClient 订阅，中止 Python 侧 LLM 生成。
        Runnable cancelUpstream = () -> {
            Disposable disposable = subscriptionRef.getAndSet(null);
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
                if (completedOrFailed.compareAndSet(false, true)) {
                    recordCallLog(
                            currentUser.tenantId(),
                            ticketId,
                            currentUser.userId(),
                            traceId,
                            "cancelled",
                            0,
                            0,
                            0,
                            elapsedMs(startedMs),
                            "CANCELLED",
                            "CLIENT_DISCONNECTED");
                }
            }
        };
        emitter.onCompletion(cancelUpstream);
        emitter.onTimeout(() -> {
            cancelUpstream.run();
            emitter.complete();
        });
        emitter.onError(ex -> cancelUpstream.run());

        Disposable subscription = aiGatewayManager.streamDiagnose(upstreamReq, traceId)
                .subscribe(
                        sse -> handleUpstreamEvent(
                                sse.event(),
                                sse.data(),
                                emitter,
                                cancelUpstream,
                                completedOrFailed,
                                currentUser,
                                ticket,
                                traceId,
                                startedMs),
                        error -> {
                            log.warn("Upstream diagnose SSE stream failed: ticketId={}, traceId={}, err={}",
                                    ticketId, traceId, error.getMessage());
                            if (completedOrFailed.compareAndSet(false, true)) {
                                recordCallLog(
                                        currentUser.tenantId(),
                                        ticketId,
                                        currentUser.userId(),
                                        traceId,
                                        "degraded",
                                        0,
                                        0,
                                        0,
                                        elapsedMs(startedMs),
                                        "DEGRADED",
                                        "AI_STREAM_UNAVAILABLE");
                            }
                            try {
                                emitter.send(SseEmitter.event()
                                        .name("error")
                                        .data("{\"errorCode\":\"AI_SERVICE_UNAVAILABLE\","
                                                + "\"userMessage\":\"AI 诊断服务暂不可用，请先人工排查\","
                                                + "\"retryable\":true}"));
                            } catch (IOException sendEx) {
                                log.debug("Client already disconnected before error SSE send: {}", sendEx.getMessage());
                            }
                            emitter.complete();
                        },
                        emitter::complete);
        subscriptionRef.set(subscription);
        return emitter;
    }

    private void handleUpstreamEvent(
            String eventName,
            String rawData,
            SseEmitter emitter,
            Runnable cancelUpstream,
            AtomicBoolean completedOrFailed,
            AuthUser currentUser,
            TicketDO ticket,
            String traceId,
            long startedMs) {
        String safeEvent = (eventName == null || eventName.isBlank()) ? "message" : eventName;
        String safeData = rawData == null ? "{}" : rawData;

        if ("interrupt".equals(safeEvent)) {
            persistHitlApprovalFromInterrupt(safeData, currentUser, ticket, traceId);
        } else if ("done".equals(safeEvent)) {
            if (completedOrFailed.compareAndSet(false, true)) {
                recordDoneUsage(safeData, currentUser, ticket.getId(), traceId, startedMs);
            }
        }

        try {
            emitter.send(SseEmitter.event().name(safeEvent).data(safeData));
        } catch (IOException ex) {
            log.info("SSE client disconnected during send, cancelling upstream stream: ticketId={}", ticket.getId());
            cancelUpstream.run();
        }
    }

    private void persistHitlApprovalFromInterrupt(
            String rawJson,
            AuthUser currentUser,
            TicketDO ticket,
            String traceId) {
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            String threadId = node.path("threadId").asText("");
            String actionType = node.path("actionType").asText("ESCALATE_P0");
            String actionPayload = node.has("actionPayload") ? node.get("actionPayload").toString() : "{}";
            if (threadId.isBlank()) {
                return;
            }

            transactionTemplate.executeWithoutResult(status -> {
                ApprovalTicketDO existing = approvalTicketMapper.selectOne(
                        new LambdaQueryWrapper<ApprovalTicketDO>()
                                .select(ApprovalTicketDO::getId)
                                .eq(ApprovalTicketDO::getLanggraphThreadId, threadId)
                                .last("LIMIT 1"));
                if (existing != null) {
                    return;
                }

                ApprovalTicketDO approval = new ApprovalTicketDO();
                approval.setTenantId(currentUser.tenantId());
                approval.setTicketId(ticket.getId());
                approval.setActionType(actionType);
                approval.setActionPayload(actionPayload);
                approval.setLanggraphThreadId(threadId);
                approval.setStatus("PENDING");
                approval.setRequesterId(currentUser.userId());
                approval.setVersion(0);
                approvalTicketMapper.insert(approval);

                TicketDO latest = ticketMapper.selectById(ticket.getId());
                if (latest != null && TicketStatusEnum.IN_PROGRESS.name().equals(latest.getStatus())) {
                    ticketMapper.transitionStatusOptimistically(
                            latest.getId(),
                            currentUser.tenantId(),
                            TicketStatusEnum.IN_PROGRESS.name(),
                            TicketStatusEnum.WAITING_APPROVAL.name(),
                            latest.getVersion(),
                            null,
                            null,
                            false,
                            OffsetDateTime.now(ZoneOffset.UTC));
                }

                TicketEventLogDO logEntity = new TicketEventLogDO();
                logEntity.setTenantId(currentUser.tenantId());
                logEntity.setTicketId(ticket.getId());
                logEntity.setEventType("APPROVAL_REQUESTED");
                logEntity.setFromStatus(latest != null ? latest.getStatus() : ticket.getStatus());
                logEntity.setToStatus(TicketStatusEnum.WAITING_APPROVAL.name());
                logEntity.setOperatorId(currentUser.userId());
                logEntity.setOperatorType("AI");
                logEntity.setDetailPayload("{\"approvalId\":" + approval.getId()
                        + ",\"actionType\":\"" + actionType + "\",\"threadId\":\"" + threadId + "\"}");
                logEntity.setTraceId(traceId);
                ticketEventLogMapper.insert(logEntity);
            });
        } catch (Exception ex) {
            log.error("Failed to persist HITL approval ticket from interrupt SSE: ticketId={}", ticket.getId(), ex);
        }
    }

    private void recordDoneUsage(
            String rawJson,
            AuthUser currentUser,
            Long ticketId,
            String traceId,
            long startedMs) {
        try {
            JsonNode meta = objectMapper.readTree(rawJson).path("meta");
            String modelName = meta.path("modelName").asText("qwen-plus");
            int prompt = meta.path("promptTokens").asInt(0);
            int completion = meta.path("completionTokens").asInt(0);
            int total = meta.path("totalTokens").asInt(prompt + completion);
            int latency = meta.path("latencyMs").asInt(elapsedMs(startedMs));

            recordCallLog(
                    currentUser.tenantId(),
                    ticketId,
                    currentUser.userId(),
                    traceId,
                    modelName,
                    prompt,
                    completion,
                    total,
                    latency,
                    "SUCCESS",
                    null);
            rateLimitQuotaManager.consumeDailyTokens(currentUser.tenantId(), total);
        } catch (Exception ex) {
            log.warn("Failed to parse diagnose done usage metadata: {}", ex.getMessage());
        }
    }

    private void recordCallLog(
            Long tenantId,
            Long ticketId,
            Long userId,
            String traceId,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            int latencyMs,
            String status,
            String errorCode) {
        try {
            AiCallLogDO callLog = new AiCallLogDO();
            callLog.setTenantId(tenantId);
            callLog.setTicketId(ticketId);
            callLog.setUserId(userId);
            callLog.setTraceId(traceId);
            callLog.setScene("DIAGNOSE");
            callLog.setModelName(modelName);
            callLog.setPromptTokens(promptTokens);
            callLog.setCompletionTokens(completionTokens);
            callLog.setTotalTokens(totalTokens);
            callLog.setLatencyMs(latencyMs);
            callLog.setStatus(status);
            callLog.setErrorCode(errorCode);
            aiCallLogMapper.insert(callLog);
        } catch (Exception ex) {
            log.warn("Failed to insert DIAGNOSE ai_call_log: ticketId={}, err={}", ticketId, ex.getMessage());
        }
    }

    private int elapsedMs(long startedMs) {
        return (int) Math.max(0L, System.currentTimeMillis() - startedMs);
    }
}
