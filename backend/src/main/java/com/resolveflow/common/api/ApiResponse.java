package com.resolveflow.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import org.slf4j.MDC;

/** 统一 API 响应信封，包含错误码、排查信息、用户提示与全链路 TraceId。 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ApiResponse<T> {

    private final boolean success;
    private final String errorCode;
    private final String errorMessage;
    private final String userMessage;
    private final String traceId;
    private final T data;

    private ApiResponse(
            boolean success,
            String errorCode,
            String errorMessage,
            String userMessage,
            String traceId,
            T data) {
        this.success = success;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.userMessage = userMessage;
        this.traceId = traceId;
        this.data = data;
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, null, null, null, currentTraceId(), data);
    }

    public static ApiResponse<Void> ok() {
        return ok(null);
    }

    public static ApiResponse<Void> fail(ErrorCodeEnum errorCode, String errorMessage, String userMessage) {
        return new ApiResponse<>(
                false,
                errorCode.getCode(),
                errorMessage,
                userMessage != null ? userMessage : errorCode.getDefaultUserMessage(),
                currentTraceId(),
                null);
    }

    private static String currentTraceId() {
        return MDC.get("traceId");
    }
}
