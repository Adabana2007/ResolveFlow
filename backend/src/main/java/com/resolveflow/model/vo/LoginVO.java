package com.resolveflow.model.vo;

import lombok.Builder;
import lombok.Getter;

/** 登录成功响应视图对象。 */
@Getter
@Builder
public class LoginVO {

    private final String accessToken;
    private final String tokenType;
    private final long expiresInSeconds;
    private final CurrentUserVO user;
}
