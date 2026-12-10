package com.resolveflow.common.constant;

/** 安全认证与跨语言内部透传请求头常量。 */
public final class SecurityConstants {

    public static final String AUTHORIZATION_HEADER = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    public static final String TENANT_ID_HEADER = "X-Tenant-Id";
    public static final String TRACEPARENT_HEADER = "traceparent";
    public static final String ACL_PUBLIC_TAG = "PUBLIC";
    public static final String ACL_EXPERT_TAG = "EXPERT";
    public static final String ACL_GROUP_PREFIX = "GROUP:";

    private SecurityConstants() {
    }
}
