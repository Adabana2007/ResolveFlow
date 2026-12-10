package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 新增工单沟通回复或内部排查备注入参。 */
@Data
public class CreateCommentDTO {

    /** 可见范围：PUBLIC 或 INTERNAL，缺省为 PUBLIC。 */
    private String visibility = "PUBLIC";

    @NotBlank(message = "content 不能为空")
    private String content;
}
