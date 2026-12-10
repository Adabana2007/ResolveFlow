package com.resolveflow.service;

import com.resolveflow.model.dto.ChangePasswordDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.dto.RegisterCustomerDTO;
import com.resolveflow.model.vo.CurrentUserVO;
import com.resolveflow.model.vo.LoginVO;

/** 认证、客户自助注册与个人密码管理服务接口。 */
public interface AuthService {

    /** 校验租户、用户名与密码并签发 JWT。 */
    LoginVO login(LoginDTO dto);

    /** 企业客户自助注册，后端强制固定角色为 CUSTOMER 并立即签发 JWT。 */
    LoginVO registerCustomer(RegisterCustomerDTO dto);

    /** 校验原密码后更新当前用户姓名与登录密码。 */
    void changePassword(ChangePasswordDTO dto);

    /** 获取当前已认证用户信息及下推给 AI 的 ACL 标签清单。 */
    CurrentUserVO getCurrentUser();
}
