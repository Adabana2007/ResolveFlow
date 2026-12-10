package com.resolveflow.common.exception;

import com.resolveflow.common.api.ErrorCodeEnum;
import lombok.Getter;

/** 可预期业务异常，携带统一错误码与面向用户的友好提示。 */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCodeEnum errorCode;
    private final String userMessage;

    public BusinessException(ErrorCodeEnum errorCode) {
        this(errorCode, errorCode.getDefaultUserMessage(), errorCode.getDefaultUserMessage());
    }

    public BusinessException(ErrorCodeEnum errorCode, String errorMessage) {
        this(errorCode, errorMessage, errorCode.getDefaultUserMessage());
    }

    public BusinessException(ErrorCodeEnum errorCode, String errorMessage, String userMessage) {
        super(errorMessage);
        this.errorCode = errorCode;
        this.userMessage = userMessage;
    }
}
