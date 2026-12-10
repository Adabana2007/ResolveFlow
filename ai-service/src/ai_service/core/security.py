"""Internal shared-token authentication guard for Java -> Python calls."""

from __future__ import annotations

import hmac

from fastapi import Depends, Header

from ai_service.core.container import AppContainer, get_container
from ai_service.core.errors import AiServiceError


def verify_internal_token(
    x_internal_token: str | None = Header(default=None, alias="X-Internal-Token"),
    container: AppContainer = Depends(get_container),
) -> str:
    """Validate X-Internal-Token in constant time to prevent timing side channels."""
    expected = container.settings.ai_internal_token
    # 恒定时间比对内部共享令牌：避免字符串短路比较暴露内部认证密钥长度或前缀。
    if not x_internal_token or not hmac.compare_digest(x_internal_token, expected):
        raise AiServiceError(
            status_code=401,
            error_code="AI_UNAUTHORIZED",
            error_message="Invalid or missing X-Internal-Token header",
            user_message="内部认证失败",
            retryable=False,
        )
    return x_internal_token
