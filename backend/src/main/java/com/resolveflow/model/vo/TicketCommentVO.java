package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;

/** 工单评论视图对象。 */
@Getter
@Builder
public class TicketCommentVO {

    private final Long id;
    private final Long authorId;
    private final String authorName;
    private final String authorRole;
    private final String visibility;
    private final String content;
    private final OffsetDateTime createTime;
}
