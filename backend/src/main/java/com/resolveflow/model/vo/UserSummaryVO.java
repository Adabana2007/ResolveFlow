package com.resolveflow.model.vo;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

/** 团队成员列表视图对象（脱敏，绝不含密码哈希）。 */
@Getter
@Builder
public class UserSummaryVO {

    private final Long id;
    private final String username;
    private final String displayName;
    private final String role;
    private final String status;
    private final List<Long> skillGroupIds;
    private final List<String> skillGroupNames;
    private final OffsetDateTime createTime;
}
