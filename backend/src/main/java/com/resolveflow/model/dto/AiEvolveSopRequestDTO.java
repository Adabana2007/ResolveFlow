package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Java 发往 Python POST /v1/ai/evolve/sop 的结单自进化请求载荷。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiEvolveSopRequestDTO {

    private String tenantId;
    private Long ticketId;
    private String ticketNo;
    private String skillGroupCode;
    private String title;
    private String description;
    private String errorLog;
    private List<AiDiagnoseStreamRequestDTO.TicketMessageDTO> comments;
}
