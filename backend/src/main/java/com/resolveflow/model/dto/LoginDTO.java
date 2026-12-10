package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 登录请求入参。 */
@Data
public class LoginDTO {

    @NotBlank(message = "tenantCode 不能为空")
    @Size(max = 64)
    private String tenantCode;

    @NotBlank(message = "username 不能为空")
    @Size(max = 64)
    private String username;

    @NotBlank(message = "password 不能为空")
    @Size(max = 128)
    private String password;
}
