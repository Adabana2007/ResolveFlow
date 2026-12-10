package com.resolveflow.model.vo;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;

/** AI 结单提炼 SOP 草稿视图对象，附带命中的旧文档正文用于前端左右 Diff 审核。 */
@Getter
@Builder
public class KbDraftVO {

    private final Long id;
    private final Long sourceTicketId;
    private final String sourceTicketNo;
    private final String sourceTicketTitle;
    private final String title;
    private final String structuredSop;
    private final String renderedMarkdown;
    private final String dedupAction;
    private final Long matchedArticleId;
    private final String matchedArticleTitle;
    private final String matchedArticleContentMd;
    private final BigDecimal similarityScore;
    private final String reviewStatus;
    private final Long reviewerId;
    private final String reviewerName;
    private final String reviewComment;
    private final OffsetDateTime reviewedTime;
    private final Integer version;
    private final OffsetDateTime createTime;
}
