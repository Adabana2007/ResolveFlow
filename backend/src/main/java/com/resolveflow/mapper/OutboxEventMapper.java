package com.resolveflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.resolveflow.model.entity.OutboxEventDO;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** Outbox 本地消息表数据访问接口。 */
public interface OutboxEventMapper extends BaseMapper<OutboxEventDO> {

    /** 命中 idx_outbox_scan 部分索引，拉取已到重试时间的待投递事件。 */
    List<OutboxEventDO> listDuePendingEvents(
            @Param("now") OffsetDateTime now,
            @Param("limit") int limit);

    /** 将已获 Broker Confirm 的事件原子标记为 SENT。 */
    int markSent(
            @Param("id") Long id,
            @Param("now") OffsetDateTime now);

    /** 投递失败时递增重试次数并回写下次退避时间，超过上限标记 FAILED。 */
    int markRetryOrFailed(
            @Param("id") Long id,
            @Param("status") String status,
            @Param("retryCount") int retryCount,
            @Param("nextRetryTime") OffsetDateTime nextRetryTime,
            @Param("lastError") String lastError,
            @Param("now") OffsetDateTime now);
}
