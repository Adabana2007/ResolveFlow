package com.resolveflow.config;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;

/** 显式配置有界隔离线程池，禁止使用 Executors 无界工厂方法避免 OOM 与线程争抢。 */
@Configuration
public class ThreadPoolConfig {

    @Bean(name = "outboxRelayExecutor", destroyMethod = "shutdown")
    public ExecutorService outboxRelayExecutor() {
        // Outbox 中继使用小核心+有界队列+CallerRunsPolicy：背压限流避免积压消息撑爆堆内存。
        return new ThreadPoolExecutor(
                2,
                4,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(128),
                new CustomizableThreadFactory("rf-outbox-"),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    @Bean(name = "afterCommitCallbackExecutor", destroyMethod = "shutdown")
    public ExecutorService afterCommitCallbackExecutor() {
        // 事务提交后外部回调与主业务线程隔离：防止上游 AI 抖动反压数据库连接池。
        return new ThreadPoolExecutor(
                4,
                8,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256),
                new CustomizableThreadFactory("rf-callback-"),
                new ThreadPoolExecutor.AbortPolicy());
    }
}
