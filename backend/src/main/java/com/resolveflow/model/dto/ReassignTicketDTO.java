package com.resolveflow.model.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 工单转派给指定同事或跨业务组转交入参。 */
@Data
public class ReassignTicketDTO {

    private Long assigneeId;

    private Long skillGroupId;

    @Size(max = 500, message = "转派说明不能超过 500 字")
    private String reason;
}
