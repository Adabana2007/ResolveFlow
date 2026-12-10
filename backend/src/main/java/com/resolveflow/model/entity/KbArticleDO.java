package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.resolveflow.common.mybatis.PgJsonbTypeHandler;
import java.time.OffsetDateTime;
import lombok.Data;

/** 正式知识库文档数据对象，映射 kb_article 表。 */
@Data
@TableName(value = "kb_article", autoResultMap = true)
public class KbArticleDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String title;
    private String contentMd;
    /** 可见层级：PUBLIC / GROUP / EXPERT。 */
    private String visibilityScope;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private String aclTags;

    private Integer activeVersion;
    private Long sourceTicketId;
    private Integer reuseCount;
    private String status;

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
