package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 手动创建正式知识库文档请求入参。 */
@Data
public class CreateKbArticleDTO {

    @NotBlank(message = "title 不能为空")
    @Size(max = 200)
    private String title;

    @NotBlank(message = "contentMd 不能为空")
    private String contentMd;

    /** 可见层级：PUBLIC / GROUP / EXPERT。 */
    @NotBlank(message = "visibilityScope 不能为空")
    private String visibilityScope;

    @NotEmpty(message = "aclTags 不能为空")
    private List<String> aclTags;
}
