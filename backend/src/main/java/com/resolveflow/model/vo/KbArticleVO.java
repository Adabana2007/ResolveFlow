package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

/** 正式知识库文档视图对象。 */
@Getter
@Builder
public class KbArticleVO {

    private final Long id;
    private final String title;
    private final String contentMd;
    private final String visibilityScope;
    private final List<String> aclTags;
    private final Integer activeVersion;
    private final Long sourceTicketId;
    private final Integer reuseCount;
    private final String status;
    private final OffsetDateTime updateTime;
}
