package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 客服手动发起事故升级或客户赔付审批单入参。 */
@Data
public class CreateApprovalDTO {

    @NotNull(message = "ticketId 不能为空")
    private Long ticketId;

    /** 审批类型：ESCALATE_P0 / COMPENSATION / BATCH_CLOSE。 */
    @NotBlank(message = "actionType 不能为空")
    private String actionType;

    @NotBlank(message = "申请事由不能为空")
    @Size(max = 500, message = "申请事由不能超过 500 字")
    private String reason;

    private String targetPriority;

    private Integer affectedOrders;

    private String amount;
}
