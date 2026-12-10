package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 工单状态流转请求入参。 */
@Data
public class TransitionTicketDTO {

    @NotBlank(message = "targetStatus 不能为空")
    private String targetStatus;

    @Size(max = 500, message = "reason 长度不能超过 500")
    private String reason;
}
