package com.resolveflow.model.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 前端发起工单 AI 流式诊断的请求入参。 */
@Data
public class CopilotDiagnoseRequestDTO {

    @Size(max = 128)
    private String threadId;

    @Size(max = 1000)
    private String userQuestion;
}
