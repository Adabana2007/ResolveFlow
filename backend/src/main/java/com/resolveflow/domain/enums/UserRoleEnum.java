package com.resolveflow.domain.enums;

/** 系统 RBAC 角色枚举。 */
public enum UserRoleEnum {
    /** 提单客户，仅可见本人单据与公开回复。 */
    CUSTOMER,
    /** 一线技术支持，负责抢单、AI 诊断与沟通回复。 */
    L1_AGENT,
    /** 二线技术专家，负责高危动作审批、SOP 发布与升级单处置。 */
    L2_EXPERT,
    /** 租户管理员，负责成员、技能组、ACL 与治理看板。 */
    ADMIN;

    public static UserRoleEnum fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("User role must not be blank");
        }
        return UserRoleEnum.valueOf(code.trim().toUpperCase());
    }
}
