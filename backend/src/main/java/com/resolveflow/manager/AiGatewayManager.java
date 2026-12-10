package com.resolveflow.manager;

import com.resolveflow.common.constant.SecurityConstants;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.model.dto.AiApprovalResumeRequestDTO;
import com.resolveflow.model.dto.AiApprovalResumeResponseDTO;
import com.resolveflow.model.dto.AiDiagnoseStreamRequestDTO;
import com.resolveflow.model.dto.AiEvolveSopRequestDTO;
import com.resolveflow.model.dto.AiEvolveSopResponseDTO;
import com.resolveflow.model.dto.AiKbPublishRequestDTO;
import com.resolveflow.model.dto.AiKbPublishResponseDTO;
import com.resolveflow.model.dto.AiTriageRequestDTO;
import com.resolveflow.model.dto.AiTriageResponseDTO;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;

/** 封装 Java 控制面到 Python AI 计算面的 HTTP/SSE 跨栈调用、W3C traceparent 透传与故障降级分类。 */
@Slf4j
@Component
public class AiGatewayManager {

    private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE_TYPE =
            new ParameterizedTypeReference<>() { };

    private final WebClient aiServiceWebClient;
    private final WebClient aiStreamWebClient;
    private final ResolveFlowProperties properties;

    public AiGatewayManager(
            @Qualifier("aiServiceWebClient") WebClient aiServiceWebClient,
            @Qualifier("aiStreamWebClient") WebClient aiStreamWebClient,
            ResolveFlowProperties properties) {
        this.aiServiceWebClient = aiServiceWebClient;
        this.aiStreamWebClient = aiStreamWebClient;
        this.properties = properties;
    }

    /**
     * 调用 Python POST /v1/ai/triage 获取结构化分诊结果。
     * 遇到 AI 宕机、超时、422 校验错误或 503 不可用时返回降级包裹对象而非抛出 500 阻断主链路。
     */
    public TriageCallOutcome callTriage(AiTriageRequestDTO request, String inheritedTraceId) {
        long startedMs = System.currentTimeMillis();
        String traceId = resolveHexTraceId(inheritedTraceId);
        String traceparent = buildTraceparent(traceId);

        try {
            AiTriageResponseDTO response = aiServiceWebClient.post()
                    .uri("/v1/ai/triage")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SecurityConstants.INTERNAL_TOKEN_HEADER, properties.getSecurity().getInternalToken())
                    .header(SecurityConstants.TRACEPARENT_HEADER, traceparent)
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(AiTriageResponseDTO.class)
                    .timeout(Duration.ofMillis(properties.getAi().getTriageTimeoutMs()))
                    .block();

            if (response == null) {
                return TriageCallOutcome.degraded("AI_EMPTY_RESPONSE", traceId, elapsedMs(startedMs));
            }
            return TriageCallOutcome.success(response, traceId, elapsedMs(startedMs));
        } catch (WebClientResponseException ex) {
            int status = ex.getStatusCode().value();
            String errorCode = status == 422 ? "AI_VALIDATION_422" : "AI_HTTP_" + status;
            log.warn("AI triage HTTP error: status={}, ticketId={}, traceId={}",
                    status, request.getTicketId(), traceId);
            return TriageCallOutcome.degraded(errorCode, traceId, elapsedMs(startedMs));
        } catch (Exception ex) {
            log.warn("AI triage unreachable or timed out (degrading to manual pool): ticketId={}, traceId={}, err={}",
                    request.getTicketId(), traceId, ex.getMessage());
            return TriageCallOutcome.degraded("AI_SERVICE_UNAVAILABLE", traceId, elapsedMs(startedMs));
        }
    }

    /** 订阅 Python POST /v1/ai/diagnose/stream 返回标准 SSE 事件流，支持下游取消时立即断流。 */
    public Flux<ServerSentEvent<String>> streamDiagnose(AiDiagnoseStreamRequestDTO request, String traceId) {
        String normalizedTraceId = resolveHexTraceId(traceId);
        String traceparent = buildTraceparent(normalizedTraceId);
        return aiStreamWebClient.post()
                .uri("/v1/ai/diagnose/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .header(SecurityConstants.INTERNAL_TOKEN_HEADER, properties.getSecurity().getInternalToken())
                .header(SecurityConstants.TRACEPARENT_HEADER, traceparent)
                .bodyValue(request)
                .retrieve()
                .bodyToFlux(SSE_TYPE);
    }

    /** 审批事务提交后回调 Python POST /v1/ai/approvals/{threadId}/resume 恢复挂起工作流。 */
    public ResumeCallOutcome resumeApproval(
            String threadId,
            AiApprovalResumeRequestDTO request,
            String inheritedTraceId) {
        long startedMs = System.currentTimeMillis();
        String traceId = resolveHexTraceId(inheritedTraceId);
        String traceparent = buildTraceparent(traceId);

        try {
            AiApprovalResumeResponseDTO response = aiServiceWebClient.post()
                    .uri("/v1/ai/approvals/{threadId}/resume", threadId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SecurityConstants.INTERNAL_TOKEN_HEADER, properties.getSecurity().getInternalToken())
                    .header(SecurityConstants.TRACEPARENT_HEADER, traceparent)
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(AiApprovalResumeResponseDTO.class)
                    .timeout(Duration.ofSeconds(30))
                    .block();
            if (response == null) {
                return ResumeCallOutcome.failed("AI_EMPTY_RESPONSE", traceId, elapsedMs(startedMs));
            }
            return ResumeCallOutcome.success(response, traceId, elapsedMs(startedMs));
        } catch (WebClientResponseException ex) {
            log.warn("AI approval resume HTTP error: status={}, threadId={}, traceId={}",
                    ex.getStatusCode().value(), threadId, traceId);
            return ResumeCallOutcome.failed("AI_HTTP_" + ex.getStatusCode().value(), traceId, elapsedMs(startedMs));
        } catch (Exception ex) {
            log.warn("AI approval resume failed: threadId={}, traceId={}, err={}",
                    threadId, traceId, ex.getMessage());
            return ResumeCallOutcome.failed("AI_SERVICE_UNAVAILABLE", traceId, elapsedMs(startedMs));
        }
    }

    /** 调用 Python POST /v1/ai/evolve/sop 执行结单四步知识自进化（脱敏、SOP 提炼与查重）。 */
    public EvolveCallOutcome callEvolveSop(AiEvolveSopRequestDTO request, String inheritedTraceId) {
        long startedMs = System.currentTimeMillis();
        String traceId = resolveHexTraceId(inheritedTraceId);
        String traceparent = buildTraceparent(traceId);

        try {
            AiEvolveSopResponseDTO response = aiServiceWebClient.post()
                    .uri("/v1/ai/evolve/sop")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SecurityConstants.INTERNAL_TOKEN_HEADER, properties.getSecurity().getInternalToken())
                    .header(SecurityConstants.TRACEPARENT_HEADER, traceparent)
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(AiEvolveSopResponseDTO.class)
                    .timeout(Duration.ofSeconds(30))
                    .block();
            if (response == null) {
                return EvolveCallOutcome.degraded("AI_EMPTY_RESPONSE", traceId, elapsedMs(startedMs));
            }
            return EvolveCallOutcome.success(response, traceId, elapsedMs(startedMs));
        } catch (WebClientResponseException ex) {
            int status = ex.getStatusCode().value();
            log.warn("AI evolve HTTP error: status={}, ticketId={}, traceId={}",
                    status, request.getTicketId(), traceId);
            return EvolveCallOutcome.degraded("AI_HTTP_" + status, traceId, elapsedMs(startedMs));
        } catch (Exception ex) {
            log.warn("AI evolve unavailable (degrading safely): ticketId={}, traceId={}, err={}",
                    request.getTicketId(), traceId, ex.getMessage());
            return EvolveCallOutcome.degraded("AI_SERVICE_UNAVAILABLE", traceId, elapsedMs(startedMs));
        }
    }

    /** 调用 Python POST /v1/ai/kb/publish 将正式知识库新版本原子写入 Milvus。 */
    public KbPublishCallOutcome callKbPublish(AiKbPublishRequestDTO request, String inheritedTraceId) {
        long startedMs = System.currentTimeMillis();
        String traceId = resolveHexTraceId(inheritedTraceId);
        String traceparent = buildTraceparent(traceId);

        try {
            AiKbPublishResponseDTO response = aiServiceWebClient.post()
                    .uri("/v1/ai/kb/publish")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SecurityConstants.INTERNAL_TOKEN_HEADER, properties.getSecurity().getInternalToken())
                    .header(SecurityConstants.TRACEPARENT_HEADER, traceparent)
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(AiKbPublishResponseDTO.class)
                    .timeout(Duration.ofSeconds(30))
                    .block();
            if (response == null) {
                return KbPublishCallOutcome.failed("AI_EMPTY_RESPONSE", traceId, elapsedMs(startedMs));
            }
            return KbPublishCallOutcome.success(response, traceId, elapsedMs(startedMs));
        } catch (WebClientResponseException ex) {
            log.warn("AI KB publish HTTP error: status={}, articleId={}, traceId={}",
                    ex.getStatusCode().value(), request.getArticleId(), traceId);
            return KbPublishCallOutcome.failed("AI_HTTP_" + ex.getStatusCode().value(), traceId, elapsedMs(startedMs));
        } catch (Exception ex) {
            log.warn("AI KB publish failed: articleId={}, traceId={}, err={}",
                    request.getArticleId(), traceId, ex.getMessage());
            return KbPublishCallOutcome.failed("AI_SERVICE_UNAVAILABLE", traceId, elapsedMs(startedMs));
        }
    }

    /** 知识文档下架归档后同步清除 Milvus 中的全部向量切片。 */
    public void callKbArchive(String tenantId, Long articleId, String inheritedTraceId) {
        String traceId = resolveHexTraceId(inheritedTraceId);
        String traceparent = buildTraceparent(traceId);
        try {
            aiServiceWebClient.post()
                    .uri("/v1/ai/kb/archive")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SecurityConstants.INTERNAL_TOKEN_HEADER, properties.getSecurity().getInternalToken())
                    .header(SecurityConstants.TRACEPARENT_HEADER, traceparent)
                    .bodyValue(java.util.Map.of("tenantId", tenantId, "articleId", articleId))
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofSeconds(15))
                    .block();
        } catch (Exception ex) {
            log.warn("AI KB archive sync failed: articleId={}, traceId={}, err={}", articleId, traceId, ex.getMessage());
        }
    }

    public String resolveHexTraceId(String candidate) {
        String raw = candidate != null && !candidate.isBlank() ? candidate : MDC.get("traceId");
        if (raw != null && raw.matches("^[0-9a-fA-F]{32}$")) {
            return raw.toLowerCase();
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private int elapsedMs(long startedMs) {
        return (int) Math.max(0L, System.currentTimeMillis() - startedMs);
    }

    private String buildTraceparent(String traceId32) {
        String spanId16 = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return "00-" + traceId32 + "-" + spanId16 + "-01";
    }

    /** 封装一次分诊调用的成功结果或降级原因。 */
    public record TriageCallOutcome(
            boolean succeeded,
            AiTriageResponseDTO response,
            String errorCode,
            String traceId,
            int latencyMs) {

        public static TriageCallOutcome success(AiTriageResponseDTO response, String traceId, int latencyMs) {
            return new TriageCallOutcome(true, response, null, traceId, latencyMs);
        }

        public static TriageCallOutcome degraded(String errorCode, String traceId, int latencyMs) {
            return new TriageCallOutcome(false, null, errorCode, traceId, latencyMs);
        }

        public Optional<AiTriageResponseDTO> responseOpt() {
            return Optional.ofNullable(response);
        }
    }

    /** 封装一次 HITL 恢复回调的成功结果或失败错误码。 */
    public record ResumeCallOutcome(
            boolean succeeded,
            AiApprovalResumeResponseDTO response,
            String errorCode,
            String traceId,
            int latencyMs) {

        public static ResumeCallOutcome success(AiApprovalResumeResponseDTO response, String traceId, int latencyMs) {
            return new ResumeCallOutcome(true, response, null, traceId, latencyMs);
        }

        public static ResumeCallOutcome failed(String errorCode, String traceId, int latencyMs) {
            return new ResumeCallOutcome(false, null, errorCode, traceId, latencyMs);
        }
    }

    /** 封装结单自进化调用结果或降级原因。 */
    public record EvolveCallOutcome(
            boolean succeeded,
            AiEvolveSopResponseDTO response,
            String errorCode,
            String traceId,
            int latencyMs) {

        public static EvolveCallOutcome success(AiEvolveSopResponseDTO response, String traceId, int latencyMs) {
            return new EvolveCallOutcome(true, response, null, traceId, latencyMs);
        }

        public static EvolveCallOutcome degraded(String errorCode, String traceId, int latencyMs) {
            return new EvolveCallOutcome(false, null, errorCode, traceId, latencyMs);
        }
    }

    /** 封装知识库版本发布到 Milvus 的调用结果。 */
    public record KbPublishCallOutcome(
            boolean succeeded,
            AiKbPublishResponseDTO response,
            String errorCode,
            String traceId,
            int latencyMs) {

        public static KbPublishCallOutcome success(AiKbPublishResponseDTO response, String traceId, int latencyMs) {
            return new KbPublishCallOutcome(true, response, null, traceId, latencyMs);
        }

        public static KbPublishCallOutcome failed(String errorCode, String traceId, int latencyMs) {
            return new KbPublishCallOutcome(false, null, errorCode, traceId, latencyMs);
        }
    }
}
