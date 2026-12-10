package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 企业客户自助注册入参；后端强制限定角色为 CUSTOMER，严禁前端指定权限角色。 */
@Data
public class RegisterCustomerDTO {

    @NotBlank(message = "企业空间标识不能为空")
    @Size(max = 64, message = "企业空间标识长度不能超过 64")
    private String tenantCode;

    @NotBlank(message = "用户名不能为空")
    @Pattern(regexp = "^[a-zA-Z0-9_.-]{3,32}$", message = "用户名需为 3-32 位字母、数字或下划线")
    private String username;

    @NotBlank(message = "姓名不能为空")
    @Size(max = 64, message = "姓名长度不能超过 64")
    private String displayName;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 64, message = "密码长度需在 6-64 位之间")
    private String password;
}
