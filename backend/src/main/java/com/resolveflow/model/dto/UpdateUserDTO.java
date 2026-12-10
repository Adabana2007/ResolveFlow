package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 管理员更新成员姓名、角色、启停状态及所属业务组入参。 */
@Data
public class UpdateUserDTO {

    @NotBlank(message = "姓名不能为空")
    @Size(max = 64, message = "姓名长度不能超过 64")
    private String displayName;

    @NotBlank(message = "角色不能为空")
    private String role;

    /** 账号状态：ACTIVE 或 DISABLED。 */
    @NotBlank(message = "状态不能为空")
    private String status;

    private List<Long> skillGroupIds;
}
