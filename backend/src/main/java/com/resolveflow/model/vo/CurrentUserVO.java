package com.resolveflow.model.vo;

import java.util.List;
import lombok.Builder;
import lombok.Getter;

/** 当前登录用户视图对象（不含密码哈希等敏感字段）。 */
@Getter
@Builder
public class CurrentUserVO {

    private final Long userId;
    private final Long tenantId;
    private final String username;
    private final String displayName;
    private final String role;
    private final List<Long> skillGroupIds;
    private final List<String> skillGroupCodes;
    private final List<String> allowedAclTags;
}
