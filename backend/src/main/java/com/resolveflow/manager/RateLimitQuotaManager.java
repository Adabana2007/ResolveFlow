package com.resolveflow.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.constant.RedisKeyConstants;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.model.entity.TenantDO;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** 基于 Redis Lua 脚本的原子滑动窗口限流与租户每日 AI Token 配额治理管理器。 */
@Slf4j
@Component
public class RateLimitQuotaManager {

    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final long DAILY_QUOTA_TTL_SECONDS = 90_000L;
    private static final int DEFAULT_DAILY_QUOTA = 500_000;

    private final StringRedisTemplate redisTemplate;
    private final TenantMapper tenantMapper;
    private final DefaultRedisScript<Long> rateLimitScript;
    private final DefaultRedisScript<Long> tokenQuotaScript;

    public RateLimitQuotaManager(StringRedisTemplate redisTemplate, TenantMapper tenantMapper) {
        this.redisTemplate = redisTemplate;
        this.tenantMapper = tenantMapper;

        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setLocation(new ClassPathResource("redis/rate_limit.lua"));
        this.rateLimitScript.setResultType(Long.class);

        this.tokenQuotaScript = new DefaultRedisScript<>();
        this.tokenQuotaScript.setLocation(new ClassPathResource("redis/token_quota.lua"));
        this.tokenQuotaScript.setResultType(Long.class);
    }

    /** 校验指定用户/租户在滑动窗口内的调用频次，超限时抛出 429 限流异常。 */
    public void assertWithinRateLimit(String scopeKey, int maxRequests, long windowMs) {
        String key = RedisKeyConstants.RATE_LIMIT_PREFIX + scopeKey;
        String nowMs = String.valueOf(System.currentTimeMillis());
        String member = nowMs + "-" + UUID.randomUUID().toString().substring(0, 8);
        Long allowed = redisTemplate.execute(
                rateLimitScript,
                List.of(key),
                nowMs,
                String.valueOf(windowMs),
                String.valueOf(maxRequests),
                member);
        if (allowed == null || allowed == 0L) {
            throw new BusinessException(
                    ErrorCodeEnum.RATE_LIMITED,
                    "Rate limit exceeded for scope=" + scopeKey,
                    "AI 诊断请求过于频繁，请稍后再试");
        }
    }

    /** 发起 AI 流式诊断前检查租户当日 Token 配额是否仍有余量。 */
    public void assertDailyQuotaAvailable(Long tenantId) {
        int dailyLimit = resolveDailyTokenQuota(tenantId);
        String key = dailyQuotaKey(tenantId);
        Long remaining = redisTemplate.execute(
                tokenQuotaScript,
                List.of(key),
                String.valueOf(dailyLimit),
                "0",
                String.valueOf(DAILY_QUOTA_TTL_SECONDS));
        if (remaining != null && remaining < 0L) {
            throw new BusinessException(
                    ErrorCodeEnum.TOKEN_QUOTA_EXCEEDED,
                    "Tenant daily token quota exhausted: tenantId=" + tenantId);
        }
    }

    /** AI 调用完成后核销实际消耗的 Token 数，失败仅记录告警避免回滚已完成响应。 */
    public void consumeDailyTokens(Long tenantId, int tokens) {
        if (tokens <= 0) {
            return;
        }
        try {
            int dailyLimit = resolveDailyTokenQuota(tenantId);
            redisTemplate.execute(
                    tokenQuotaScript,
                    List.of(dailyQuotaKey(tenantId)),
                    String.valueOf(dailyLimit),
                    String.valueOf(tokens),
                    String.valueOf(DAILY_QUOTA_TTL_SECONDS));
        } catch (Exception ex) {
            log.warn("Failed to record tenant daily token usage in Redis: tenantId={}, tokens={}",
                    tenantId, tokens, ex);
        }
    }

    private int resolveDailyTokenQuota(Long tenantId) {
        TenantDO tenant = tenantMapper.selectOne(new LambdaQueryWrapper<TenantDO>()
                .select(TenantDO::getDailyTokenQuota)
                .eq(TenantDO::getId, tenantId));
        return tenant != null && tenant.getDailyTokenQuota() != null
                ? tenant.getDailyTokenQuota()
                : DEFAULT_DAILY_QUOTA;
    }

    private String dailyQuotaKey(Long tenantId) {
        String day = OffsetDateTime.now(ZoneOffset.UTC).format(DAY_FORMATTER);
        return RedisKeyConstants.TENANT_QUOTA_PREFIX + tenantId + ":" + day;
    }
}
