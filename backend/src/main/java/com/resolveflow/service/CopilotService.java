package com.resolveflow.service;

import com.resolveflow.model.dto.CopilotDiagnoseRequestDTO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 工单 AI 流式诊断网关服务接口。 */
public interface CopilotService {

    /** 校验限流与配额后建立 SSE 透传流；客户端断连时主动取消上游 AI 生成。 */
    SseEmitter streamTicketDiagnosis(Long ticketId, CopilotDiagnoseRequestDTO dto);
}
