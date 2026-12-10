package com.resolveflow.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Data;

/** 系统用户数据对象，映射 sys_user 表。 */
@Data
@TableName("sys_user")
public class SysUserDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String username;
    private String passwordHash;
    private String displayName;
    private String email;
    /** RBAC 角色编码：CUSTOMER / L1_AGENT / L2_EXPERT / ADMIN。 */
    private String role;
    /** 客户等级：STANDARD / VIP / ENTERPRISE。 */
    private String customerTier;
    /** 账号状态：ACTIVE / DISABLED。 */
    private String status;

    @TableLogic
    @TableField("is_deleted")
    private Boolean deleted;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updateTime;
}
