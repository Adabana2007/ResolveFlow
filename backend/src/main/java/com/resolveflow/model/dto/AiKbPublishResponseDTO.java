package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/** Python Milvus 原子版本发布响应。 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiKbPublishResponseDTO {

    private Long articleId;
    private Integer version;
    private Integer parentCount;
    private Integer childChunkCount;
    private Integer cleanedOldChunkCount;
    private AiTriageResponseDTO.AiMetaDTO meta;
}
