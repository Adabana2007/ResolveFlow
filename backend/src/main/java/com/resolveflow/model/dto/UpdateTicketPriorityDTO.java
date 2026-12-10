package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 调整工单紧急度（并重算 SLA 时效）入参。 */
@Data
public class UpdateTicketPriorityDTO {

    @NotBlank(message = "priority 不能为空")
    private String priority;

    @Size(max = 500, message = "调整原因不能超过 500 字")
    private String reason;
}
