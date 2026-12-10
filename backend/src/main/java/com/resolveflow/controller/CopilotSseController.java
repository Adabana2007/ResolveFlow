package com.resolveflow.controller;

import com.resolveflow.model.dto.CopilotDiagnoseRequestDTO;
import com.resolveflow.service.CopilotService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 工单 AI 流式诊断 SSE 网关控制器。 */
@RestController
@RequestMapping("/api/v1/copilot")
@RequiredArgsConstructor
public class CopilotSseController {

    private final CopilotService copilotService;

    @PostMapping(value = "/tickets/{ticketId}/diagnose/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public SseEmitter streamDiagnosis(
            @PathVariable Long ticketId,
            @Valid @RequestBody(required = false) CopilotDiagnoseRequestDTO dto,
            HttpServletResponse response) {
        // 显式关闭反向代理缓冲：防止 Nginx 缓冲流式分片导致前端 60 秒空白断流（SOP-API-003）。
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        return copilotService.streamTicketDiagnosis(ticketId, dto);
    }
}
