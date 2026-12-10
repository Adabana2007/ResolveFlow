package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 创建工单请求入参。 */
@Data
public class CreateTicketDTO {

    @NotBlank(message = "title 不能为空")
    @Size(max = 200, message = "title 长度不能超过 200")
    private String title;

    @NotBlank(message = "description 不能为空")
    private String description;

    private String errorLog;

    /** 可选初始优先级（默认 P2，进单分诊完成后可被调整）。 */
    private String priority;

    /** 可选初始技能组 ID。 */
    private Long skillGroupId;
}
