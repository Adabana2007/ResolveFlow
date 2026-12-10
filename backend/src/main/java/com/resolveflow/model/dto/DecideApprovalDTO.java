package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** L2 专家审批高危动作请求入参。 */
@Data
public class DecideApprovalDTO {

    /** 审批结论：APPROVED 或 REJECTED。 */
    @NotBlank(message = "decision 不能为空")
    private String decision;

    @Size(max = 500, message = "decisionComment 长度不能超过 500")
    private String decisionComment;
}
