package com.resolveflow.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 当前用户修改个人姓名或登录密码入参。 */
@Data
public class ChangePasswordDTO {

    @Size(max = 64, message = "姓名长度不能超过 64")
    private String displayName;

    @NotBlank(message = "原密码不能为空")
    private String oldPassword;

    @NotBlank(message = "新密码不能为空")
    @Size(min = 6, max = 64, message = "新密码长度需在 6-64 位之间")
    private String newPassword;
}
