package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 创建技能组入参。 */
@Data
public class CreateSkillGroupDTO {

    @NotBlank(message = "groupCode 不能为空")
    @Size(max = 64)
    private String groupCode;

    @NotBlank(message = "groupName 不能为空")
    @Size(max = 64)
    private String groupName;

    @Size(max = 255)
    private String description;
}
