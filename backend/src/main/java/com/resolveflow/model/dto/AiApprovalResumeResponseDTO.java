package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/** Python 恢复 LangGraph 挂起线程后的最终响应。 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiApprovalResumeResponseDTO {

    private String threadId;
    private String status;
    private String finalDiagnosis;
    private String replyDraft;
    private AiTriageResponseDTO.AiMetaDTO meta;
}
