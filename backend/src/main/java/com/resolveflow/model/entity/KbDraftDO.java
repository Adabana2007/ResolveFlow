package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.resolveflow.common.mybatis.PgJsonbTypeHandler;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.Data;

/** AI 结单自进化 SOP 草稿数据对象，映射 kb_draft 表。 */
@Data
@TableName(value = "kb_draft", autoResultMap = true)
public class KbDraftDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private Long sourceTicketId;
    private String title;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private String structuredSop;

    /** 向量查重建议：NEW / UPDATE / DUPLICATE。 */
    private String dedupAction;
    private Long matchedArticleId;
    /** 与已有文档的最高向量相似度，保留四位小数。 */
    private BigDecimal similarityScore;
    /** 审核状态：PENDING / PUBLISHED / REJECTED。 */
    private String reviewStatus;
    private Long reviewerId;
    private String reviewComment;
    private OffsetDateTime reviewedTime;

    @Version
    private Integer version;

    @TableLogic
    @TableField("is_deleted")
    private Boolean deleted;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
