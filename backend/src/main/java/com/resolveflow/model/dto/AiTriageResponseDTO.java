package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import lombok.Data;

/** Python AI 计算面返回的进单分诊结果，忽略未知字段以防止跨栈升级契约漂移。 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiTriageResponseDTO {

    private String priority;
    private String skillGroupCode;
    private String summary;
    private List<String> suspectedErrorCodes;
    private Double confidence;
    private List<SimilarTicketDTO> similarTickets;
    private AiMetaDTO meta;

    /** Python 返回的相似历史工单项。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SimilarTicketDTO {
        private Long articleId;
        private Long sourceTicketId;
        private String title;
        private Double score;
        private String snippet;
    }

    /** Python 返回的 Token 消耗、耗时与 W3C TraceId 元数据。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class AiMetaDTO {
        private String modelName;
        private Integer promptTokens;
        private Integer completionTokens;
        private Integer totalTokens;
        private Integer latencyMs;
        private String traceId;
    }
}
