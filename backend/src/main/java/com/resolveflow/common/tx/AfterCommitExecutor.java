package com.resolveflow.common.tx;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 事务提交后副作用执行器，防止外部回调或 MQ 触发先于数据库提交执行。 */
@Slf4j
@Component
public class AfterCommitExecutor {

    /**
     * 在当前事务成功提交后执行指定动作；若当前不在事务内则立即执行。
     * 回调内部异常会被捕获并记录日志，避免污染已完成提交的业务响应。
     */
    public void runAfterCommit(String actionName, Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    executeSafely(actionName, action);
                }
            });
            return;
        }
        executeSafely(actionName, action);
    }

    private void executeSafely(String actionName, Runnable action) {
        try {
            action.run();
        } catch (Exception ex) {
            // 事务已提交，外部副作用失败只记录告警并交由 Outbox/重试兜底，不能回滚已落库数据。
            log.error("AfterCommit action failed: actionName={}", actionName, ex);
        }
    }
}
