package com.resolveflow.common.constant;

/** Redis 分布式锁、限流与配额 Key 命名模板。 */
public final class RedisKeyConstants {

    public static final String TICKET_CLAIM_LOCK_PREFIX = "rf:lock:ticket:claim:";
    public static final String RATE_LIMIT_PREFIX = "rf:ratelimit:";
    public static final String TENANT_QUOTA_PREFIX = "rf:quota:";

    private RedisKeyConstants() {
    }
}
