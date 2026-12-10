package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.resolveflow.common.context.AclContext;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Java SSE 网关发往 Python POST /v1/ai/diagnose/stream 的请求载荷。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiDiagnoseStreamRequestDTO {

    private String threadId;
    private Long ticketId;
    private String ticketNo;
    private Long customerId;
    private String title;
    private String description;
    private String errorLog;
    private String priority;
    private String userQuestion;
    private List<TicketMessageDTO> recentComments;
    private AclContext aclContext;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TicketMessageDTO {
        private String authorRole;
        private String visibility;
        private String content;
        private OffsetDateTime createTime;
    }
}
