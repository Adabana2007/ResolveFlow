package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Java AfterCommit 发往 Python POST /v1/ai/kb/publish 的知识库发布请求载荷。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiKbPublishRequestDTO {

    private String tenantId;
    private Long articleId;
    private Integer version;
    private String docType;
    private String title;
    private String contentMd;
    private List<String> aclTags;
    private Long sourceTicketId;
}
