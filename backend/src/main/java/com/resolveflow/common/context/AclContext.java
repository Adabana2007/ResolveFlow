package com.resolveflow.common.context;

import com.resolveflow.common.constant.SecurityConstants;
import java.util.ArrayList;
import java.util.List;

/** 下推给 Python AI 计算面的权威权限上下文，用于 Milvus Pre-filter ACL 前置过滤。 */
public record AclContext(
        String tenantId,
        Long userId,
        String role,
        List<String> skillGroupCodes,
        List<String> allowedAclTags) {

    public AclContext {
        skillGroupCodes = skillGroupCodes == null ? List.of() : List.copyOf(skillGroupCodes);
        allowedAclTags = allowedAclTags == null ? List.of() : List.copyOf(allowedAclTags);
    }

    /** 根据当前用户角色与技能组计算允许命中的知识库 ACL 标签白名单。 */
    public static AclContext fromAuthUser(AuthUser user) {
        List<String> tags = new ArrayList<>();
        tags.add(SecurityConstants.ACL_PUBLIC_TAG);

        // 客户只能看公开文档，L1 可看所属技能组文档，L2 专家与管理员额外解锁高敏 EXPERT 文档。
        if (!"CUSTOMER".equals(user.role())) {
            for (String code : user.skillGroupCodes()) {
                tags.add(SecurityConstants.ACL_GROUP_PREFIX + code);
            }
        }
        if ("L2_EXPERT".equals(user.role()) || "ADMIN".equals(user.role())) {
            tags.add(SecurityConstants.ACL_EXPERT_TAG);
        }
        return new AclContext(
                String.valueOf(user.tenantId()),
                user.userId(),
                user.role(),
                user.skillGroupCodes(),
                tags);
    }
}
