package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 编辑正式知识库文档标题、正文与可见范围的入参。 */
@Data
public class UpdateKbArticleDTO {

    @NotBlank(message = "title 不能为空")
    @Size(max = 200, message = "title 长度不能超过 200")
    private String title;

    @NotBlank(message = "contentMd 不能为空")
    private String contentMd;

    @NotBlank(message = "visibilityScope 不能为空")
    private String visibilityScope;

    @NotEmpty(message = "aclTags 不能为空")
    private List<String> aclTags;
}
