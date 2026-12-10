package com.resolveflow.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 调用 Python POST /v1/ai/triage 的请求载荷，严格遵循 OpenAPI camelCase 契约。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiTriageRequestDTO {

    private String tenantId;
    private Long ticketId;
    private String ticketNo;
    private String title;
    private String description;
    private String errorLog;
    private List<String> availableSkillGroups;
}
