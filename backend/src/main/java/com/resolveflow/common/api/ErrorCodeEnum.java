package com.resolveflow.common.api;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 全局业务与系统错误码枚举，统一映射 HTTP 状态码与用户可读提示。 */
@Getter
public enum ErrorCodeEnum {

    /** 通用参数校验或请求格式错误。 */
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "ERR_COMMON_40001", "请求参数不合法"),

    /** 缺少必填请求头。 */
    MISSING_HEADER(HttpStatus.BAD_REQUEST, "ERR_COMMON_40002", "缺少必填请求头"),

    /** 未认证或令牌无效。 */
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "ERR_AUTH_40101", "登录凭据无效或已过期，请重新登录"),

    /** JWT Issuer 校验不匹配。 */
    INVALID_TOKEN_ISSUER(HttpStatus.UNAUTHORIZED, "ERR_AUTH_40108", "令牌签发方不合法"),

    /** 用户名或密码错误。 */
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "ERR_AUTH_40102", "用户名或密码错误"),

    /** 无权访问目标资源或操作。 */
    FORBIDDEN(HttpStatus.FORBIDDEN, "ERR_AUTH_40302", "当前角色无权执行该操作"),

    /** 资源不存在或无权可见。 */
    NOT_FOUND(HttpStatus.NOT_FOUND, "ERR_COMMON_40401", "请求的资源不存在"),

    /** 工单状态流转不合法。 */
    INVALID_TICKET_TRANSITION(HttpStatus.CONFLICT, "ERR_TICKET_40901", "当前工单状态不允许执行该流转"),

    /** 并发抢单或审批乐观锁冲突。 */
    CONCURRENT_CONFLICT(HttpStatus.CONFLICT, "ERR_API_40905", "资源已被其他操作更新，请刷新后重试"),

    /** 租户或技能组编码重复。 */
    DUPLICATE_RESOURCE(HttpStatus.CONFLICT, "ERR_COMMON_40902", "资源编码已存在"),

    /** 触发 Redis Lua 滑动窗口限流。 */
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "ERR_API_42901", "请求过于频繁，请稍后再试"),

    /** 租户当日 AI Token 配额已耗尽。 */
    TOKEN_QUOTA_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "ERR_AI_42902", "当前租户今日 AI 配额已用尽"),

    /** 系统内部未预期异常。 */
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "ERR_COMMON_50000", "系统开小差了，请稍后重试");

    private final HttpStatus httpStatus;
    private final String code;
    private final String defaultUserMessage;

    ErrorCodeEnum(HttpStatus httpStatus, String code, String defaultUserMessage) {
        this.httpStatus = httpStatus;
        this.code = code;
        this.defaultUserMessage = defaultUserMessage;
    }
}
