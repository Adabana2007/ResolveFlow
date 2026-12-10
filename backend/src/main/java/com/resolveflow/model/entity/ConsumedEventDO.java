package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Data;

/** MQ 消费端幂等去重表数据对象，映射 consumed_event 表。 */
@Data
@TableName("consumed_event")
public class ConsumedEventDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;
    private String consumerGroup;
    private Long tenantId;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
