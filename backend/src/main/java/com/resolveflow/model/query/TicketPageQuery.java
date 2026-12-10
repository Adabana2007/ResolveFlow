package com.resolveflow.model.query;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

/** 工单大厅分页与多条件筛选查询对象。 */
@Data
public class TicketPageQuery {

    private String status;
    private String priority;
    private Long skillGroupId;
    private Long assigneeId;
    private Boolean mineOnly;
    private String keyword;

    @Min(value = 1, message = "pageNum 最小为 1")
    private long pageNum = 1L;

    @Min(value = 1, message = "pageSize 最小为 1")
    @Max(value = 100, message = "pageSize 最大为 100")
    private long pageSize = 20L;
}
