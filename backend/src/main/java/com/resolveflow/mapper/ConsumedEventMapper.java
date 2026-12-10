package com.resolveflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.resolveflow.model.entity.ConsumedEventDO;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Param;

/** MQ 消费端幂等去重表数据访问接口。 */
public interface ConsumedEventMapper extends BaseMapper<ConsumedEventDO> {

    /** 原子占位幂等消费记录；首次消费返回 1，重复投递返回 0 且绝不触发 PG 事务中止。 */
    int insertIgnoreConflict(
            @Param("eventId") String eventId,
            @Param("consumerGroup") String consumerGroup,
            @Param("tenantId") Long tenantId,
            @Param("now") OffsetDateTime now);
}
