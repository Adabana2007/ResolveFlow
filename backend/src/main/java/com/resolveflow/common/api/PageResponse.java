package com.resolveflow.common.api;

import java.util.List;
import lombok.Getter;

/** 统一分页响应载体，空结果集始终返回空列表而非 null。 */
@Getter
public final class PageResponse<T> {

    private final List<T> records;
    private final long total;
    private final long pageNum;
    private final long pageSize;

    public PageResponse(List<T> records, long total, long pageNum, long pageSize) {
        this.records = records == null ? List.of() : List.copyOf(records);
        this.total = total;
        this.pageNum = pageNum;
        this.pageSize = pageSize;
    }
}
