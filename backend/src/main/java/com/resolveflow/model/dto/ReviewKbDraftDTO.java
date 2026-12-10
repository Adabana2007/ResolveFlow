package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 专家审核 AI 提炼 SOP 草稿并决定发布或驳回的请求入参。 */
@Data
public class ReviewKbDraftDTO {

    /** 审核动作：PUBLISH 或 REJECT。 */
    @NotBlank(message = "action 不能为空")
    private String action;

    @Size(max = 500)
    private String reviewComment;

    /** 发布时可选覆盖草稿标题、Markdown 正文与 ACL 权限标签。 */
    @Size(max = 200)
    private String titleOverride;
    private String contentMdOverride;
    private String visibilityScope;
    private List<String> aclTags;
}
