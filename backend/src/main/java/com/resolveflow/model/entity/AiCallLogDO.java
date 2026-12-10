package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Data;

/** AI 调用审计与 Token 成本台账数据对象，映射只追加表 ai_call_log。 */
@Data
@TableName("ai_call_log")
public class AiCallLogDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private Long ticketId;
    private Long userId;
    private String traceId;
    /** 调用场景：TRIAGE / DIAGNOSE / EVOLVE / KB_PUBLISH。 */
    private String scene;
    private String modelName;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    /** 端到端调用耗时（毫秒）。 */
    private Integer latencyMs;
    /** 调用状态：SUCCESS / FAILED / CANCELLED / DEGRADED。 */
    private String status;
    private String errorCode;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
