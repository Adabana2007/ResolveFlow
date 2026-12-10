package com.resolveflow.common.exception;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.common.api.ErrorCodeEnum;
import jakarta.validation.ConstraintViolationException;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 全局 REST 异常处理切面，确保客户端入参错误稳定映射为 400 而非兜底 500。 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(BusinessException ex) {
        ErrorCodeEnum code = ex.getErrorCode();
        log.warn("Business exception: code={}, message={}", code.getCode(), ex.getMessage());
        return ResponseEntity.status(code.getHttpStatus())
                .body(ApiResponse.fail(code, ex.getMessage(), ex.getUserMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationException(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .collect(Collectors.joining("; "));
        return ResponseEntity.status(ErrorCodeEnum.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.fail(ErrorCodeEnum.BAD_REQUEST, detail, "请求参数校验失败：" + detail));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        return ResponseEntity.status(ErrorCodeEnum.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.fail(ErrorCodeEnum.BAD_REQUEST, ex.getMessage(), "请求参数约束不满足"));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        String detail = "Missing required header: " + ex.getHeaderName();
        return ResponseEntity.status(ErrorCodeEnum.MISSING_HEADER.getHttpStatus())
                .body(ApiResponse.fail(ErrorCodeEnum.MISSING_HEADER, detail, "缺少必填请求头：" + ex.getHeaderName()));
    }

    @ExceptionHandler({
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class,
        HttpMessageNotReadableException.class,
        IllegalArgumentException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex) {
        log.warn("Client bad request: {}", ex.getMessage());
        return ResponseEntity.status(ErrorCodeEnum.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.fail(ErrorCodeEnum.BAD_REQUEST, ex.getMessage(), "请求参数格式不正确"));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuthentication(AuthenticationException ex) {
        return ResponseEntity.status(ErrorCodeEnum.UNAUTHORIZED.getHttpStatus())
                .body(ApiResponse.fail(ErrorCodeEnum.UNAUTHORIZED, ex.getMessage(), ErrorCodeEnum.UNAUTHORIZED.getDefaultUserMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(ErrorCodeEnum.FORBIDDEN.getHttpStatus())
                .body(ApiResponse.fail(ErrorCodeEnum.FORBIDDEN, ex.getMessage(), ErrorCodeEnum.FORBIDDEN.getDefaultUserMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        log.error("Unhandled server exception", ex);
        return ResponseEntity.status(ErrorCodeEnum.INTERNAL_ERROR.getHttpStatus())
                .body(ApiResponse.fail(
                        ErrorCodeEnum.INTERNAL_ERROR,
                        "Internal server error",
                        ErrorCodeEnum.INTERNAL_ERROR.getDefaultUserMessage()));
    }

    private String formatFieldError(FieldError error) {
        return error.getField() + ": " + error.getDefaultMessage();
    }
}
