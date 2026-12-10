package com.resolveflow.common.context;

import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.exception.BusinessException;

/** 基于 ThreadLocal 的请求级用户上下文持有器，调用方必须在 finally 中清理防止线程复用串号。 */
public final class UserContextHolder {

    private static final ThreadLocal<AuthUser> CONTEXT = new ThreadLocal<>();

    private UserContextHolder() {
    }

    public static void set(AuthUser user) {
        CONTEXT.set(user);
    }

    public static AuthUser getOrNull() {
        return CONTEXT.get();
    }

    /** 获取当前已认证用户；若上下文缺失则抛出未认证异常。 */
    public static AuthUser requireCurrentUser() {
        AuthUser user = CONTEXT.get();
        if (user == null) {
            throw new BusinessException(ErrorCodeEnum.UNAUTHORIZED, "Authentication context is missing");
        }
        return user;
    }

    /** 释放当前线程绑定的用户上下文，必须在请求过滤器 finally 中调用。 */
    public static void clear() {
        CONTEXT.remove();
    }
}
