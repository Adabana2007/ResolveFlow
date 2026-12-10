package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import lombok.Data;

/** 更新知识库文档 ACL 权限标签请求入参。 */
@Data
public class UpdateKbAclDTO {

    @NotBlank(message = "visibilityScope 不能为空")
    private String visibilityScope;

    @NotEmpty(message = "aclTags 不能为空")
    private List<String> aclTags;
}
