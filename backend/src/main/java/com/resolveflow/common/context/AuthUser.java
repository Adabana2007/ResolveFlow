package com.resolveflow.common.context;

import java.util.List;

/** 当前已认证用户的权威身份上下文，由 JWT 校验后构造。 */
public record AuthUser(
        Long userId,
        Long tenantId,
        String username,
        String displayName,
        String role,
        List<Long> skillGroupIds,
        List<String> skillGroupCodes) {

    public AuthUser {
        skillGroupIds = skillGroupIds == null ? List.of() : List.copyOf(skillGroupIds);
        skillGroupCodes = skillGroupCodes == null ? List.of() : List.copyOf(skillGroupCodes);
    }
}
