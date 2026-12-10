package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 管理员新增团队成员入参。 */
@Data
public class CreateUserDTO {

    @NotBlank(message = "用户名不能为空")
    @Pattern(regexp = "^[a-zA-Z0-9_.-]{3,32}$", message = "用户名需为 3-32 位字母、数字或下划线")
    private String username;

    @NotBlank(message = "姓名不能为空")
    @Size(max = 64, message = "姓名长度不能超过 64")
    private String displayName;

    @NotBlank(message = "初始密码不能为空")
    @Size(min = 6, max = 64, message = "密码长度需在 6-64 位之间")
    private String password;

    /** 角色：CUSTOMER / L1_AGENT / L2_EXPERT / ADMIN。 */
    @NotBlank(message = "角色不能为空")
    private String role;

    private List<Long> skillGroupIds;
}
