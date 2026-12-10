"""Unified error envelope and FastAPI exception handlers matching OpenAPI contract."""

from __future__ import annotations

import logging
from typing import Any

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from ai_service.core.tracing import get_current_trace_id

logger = logging.getLogger(__name__)


class AiServiceError(Exception):
    """Domain or upstream error with explicit HTTP status and retryability semantics."""

    def __init__(
        self,
        *,
        status_code: int,
        error_code: str,
        error_message: str,
        user_message: str,
        retryable: bool,
        details: dict[str, Any] | None = None,
    ) -> None:
        super().__init__(error_message)
        self.status_code = status_code
        self.error_code = error_code
        self.error_message = error_message
        self.user_message = user_message
        self.retryable = retryable
        self.details = details


def build_error_payload(
    *,
    error_code: str,
    error_message: str,
    user_message: str,
    retryable: bool,
    details: dict[str, Any] | None = None,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "errorCode": error_code,
        "errorMessage": error_message,
        "userMessage": user_message,
        "traceId": get_current_trace_id(),
        "retryable": retryable,
    }
    if details is not None:
        payload["details"] = details
    return payload


def register_exception_handlers(app: FastAPI) -> None:
    """Register unified exception handlers so Java control plane can act on status codes."""

    @app.exception_handler(AiServiceError)
    async def handle_ai_service_error(_: Request, exc: AiServiceError) -> JSONResponse:
        logger.warning(
            "AiServiceError status=%s code=%s retryable=%s msg=%s",
            exc.status_code,
            exc.error_code,
            exc.retryable,
            exc.error_message,
        )
        return JSONResponse(
            status_code=exc.status_code,
            content=build_error_payload(
                error_code=exc.error_code,
                error_message=exc.error_message,
                user_message=exc.user_message,
                retryable=exc.retryable,
                details=exc.details,
            ),
        )

    @app.exception_handler(RequestValidationError)
    async def handle_validation_error(_: Request, exc: RequestValidationError) -> JSONResponse:
        # 契约校验失败返回 422 且明确 retryable=False：避免 Java MQ 消费者陷入毒丸死循环重试。
        return JSONResponse(
            status_code=422,
            content=build_error_payload(
                error_code="AI_VALIDATION_ERROR",
                error_message="Request schema validation failed",
                user_message="请求参数不符合 AI 接口契约",
                retryable=False,
                details={"errors": exc.errors()},
            ),
        )

    @app.exception_handler(Exception)
    async def handle_unexpected_error(_: Request, exc: Exception) -> JSONResponse:
        logger.exception("Unhandled error in ai-service: %s", exc)
        return JSONResponse(
            status_code=503,
            content=build_error_payload(
                error_code="AI_SERVICE_UNAVAILABLE",
                error_message="Internal AI service error",
                user_message="AI 服务暂不可用，请稍后重试或转人工处理",
                retryable=True,
            ),
        )
