package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.resolveflow.common.context.AclContext;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Java AfterCommit 回调 Python POST /v1/ai/approvals/{threadId}/resume 的载荷。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiApprovalResumeRequestDTO {

    private Long approvalTicketId;
    private String decision;
    private Long approverId;
    private String decisionComment;
    private AclContext aclContext;
}
