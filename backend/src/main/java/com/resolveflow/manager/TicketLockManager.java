package com.resolveflow.manager;

import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.constant.RedisKeyConstants;
import com.resolveflow.common.exception.BusinessException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

/** 基于 Redisson 的抢单辅助分布式锁管理器，在数据库乐观锁之前拦截并发流量风暴。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TicketLockManager {

    private static final long LOCK_LEASE_SECONDS = 5L;

    private final RedissonClient redissonClient;

    /**
     * 尝试以零等待方式获取工单抢单锁并执行业务动作。
     * 抢锁失败直接返回 409 冲突；若 Redis 暂时不可用则记录告警并降级放行，由数据库乐观锁兜底强一致性。
     */
    public <T> T executeWithClaimLock(Long tenantId, Long ticketId, Supplier<T> action) {
        String lockKey = RedisKeyConstants.TICKET_CLAIM_LOCK_PREFIX + tenantId + ":" + ticketId;
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;
        try {
            // 抢单场景采用 waitTime=0 快速失败：避免 200 并发线程原地阻塞耗尽 Servlet 线程池。
            locked = lock.tryLock(0L, LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
            if (!locked) {
                throw new BusinessException(
                        ErrorCodeEnum.CONCURRENT_CONFLICT,
                        "Ticket claim lock contended: ticketId=" + ticketId,
                        "该工单正在被其他客服抢单，请刷新重试");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "Interrupted while acquiring claim lock");
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // Redis 抖动时不能阻断抢单主链路：降级交由 PostgreSQL version 条件更新保证仅 1 人成功。
            log.warn("Redis claim lock unavailable, falling back to PG optimistic lock: ticketId={}", ticketId, ex);
        }

        try {
            return action.get();
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                try {
                    lock.unlock();
                } catch (Exception ex) {
                    log.warn("Failed to release claim lock cleanly: key={}", lockKey, ex);
                }
            }
        }
    }
}
