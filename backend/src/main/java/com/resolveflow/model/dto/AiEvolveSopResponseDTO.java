package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.util.List;
import lombok.Data;

/** Python 结单自进化管道返回的结构化 SOP 与查重分级响应。 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiEvolveSopResponseDTO {

    private Boolean worthSaving;
    private String gateReason;
    private String dedupAction;
    private Long matchedArticleId;
    private BigDecimal similarityScore;
    private StructuredSopDTO structuredSop;
    private AiTriageResponseDTO.AiMetaDTO meta;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StructuredSopDTO {
        private String title;
        private String symptom;
        private String rootCause;
        private List<String> troubleshootingSteps;
        private String resolution;
        private List<String> errorCodes;
        private List<String> suggestedAclTags;
        private Integer piiRedactedCount;
    }
}
