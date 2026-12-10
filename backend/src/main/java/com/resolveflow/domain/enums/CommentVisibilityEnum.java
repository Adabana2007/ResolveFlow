package com.resolveflow.domain.enums;

/** 工单评论可见范围枚举。 */
public enum CommentVisibilityEnum {
    /** 公开沟通记录，客户与客服均可见。 */
    PUBLIC,
    /** 团队内部排查备注，仅 L1/L2/ADMIN 可见。 */
    INTERNAL;

    public static CommentVisibilityEnum fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Comment visibility must not be blank");
        }
        return CommentVisibilityEnum.valueOf(code.trim().toUpperCase());
    }
}
