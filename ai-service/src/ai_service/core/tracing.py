"""W3C traceparent extraction, OpenTelemetry span propagation, and fail-open Langfuse tracer."""

from __future__ import annotations

import logging
import re
import uuid
from contextvars import ContextVar
from typing import Any

from opentelemetry import trace
from opentelemetry.sdk.resources import Resource
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator
from starlette.middleware.base import BaseHTTPMiddleware
from starlette.requests import Request
from starlette.responses import Response

from ai_service.core.config import Settings

logger = logging.getLogger(__name__)

_TRACE_ID_CTX: ContextVar[str] = ContextVar("trace_id", default="")
_TRACEPARENT_RE = re.compile(r"^[0-9a-f]{2}-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$")
_PROPAGATOR = TraceContextTextMapPropagator()


def init_telemetry(service_name: str) -> None:
    """Initialize OpenTelemetry TracerProvider once for the FastAPI process."""
    if isinstance(trace.get_tracer_provider(), TracerProvider):
        return
    provider = TracerProvider(resource=Resource.create({"service.name": service_name}))
    trace.set_tracer_provider(provider)


def parse_trace_id_from_header(traceparent: str | None) -> str:
    """Extract 32-hex traceId from W3C traceparent or generate a fresh traceId."""
    if traceparent:
        match = _TRACEPARENT_RE.match(traceparent.strip().lower())
        if match:
            return match.group(1)
    return uuid.uuid4().hex


def get_current_trace_id() -> str:
    return _TRACE_ID_CTX.get() or uuid.uuid4().hex


class TraceparentMiddleware(BaseHTTPMiddleware):
    """Correlate Java and Python requests under the exact same W3C traceId."""

    async def dispatch(self, request: Request, call_next: Any) -> Response:
        raw_traceparent = request.headers.get("traceparent")
        trace_id = parse_trace_id_from_header(raw_traceparent)
        ctx_token = _TRACE_ID_CTX.set(trace_id)

        carrier = {"traceparent": raw_traceparent} if raw_traceparent else {}
        parent_ctx = _PROPAGATOR.extract(carrier=carrier)
        tracer = trace.get_tracer("resolveflow.ai-service")
        try:
            with tracer.start_as_current_span(
                f"{request.method} {request.url.path}",
                context=parent_ctx,
            ) as span:
                span.set_attribute("resolveflow.trace_id", trace_id)
                response = await call_next(request)
                response.headers["X-Trace-Id"] = trace_id
                return response
        finally:
            _TRACE_ID_CTX.reset(ctx_token)


class LangfuseObserver:
    """Fail-open Langfuse v2 trace recorder aligned with incoming W3C traceId."""

    def __init__(self, settings: Settings) -> None:
        self._client: Any | None = None
        if settings.has_real_langfuse_keys:
            try:
                from langfuse import Langfuse

                self._client = Langfuse(
                    public_key=settings.langfuse_public_key,
                    secret_key=settings.langfuse_secret_key,
                    host=settings.langfuse_host,
                )
            except Exception as exc:  # noqa: BLE001
                # 可观测旁路初始化失败绝不阻塞主业务启动，降级为本地结构化日志。
                logger.warning("Langfuse init failed, running without remote trace export: %s", exc)

    @property
    def enabled(self) -> bool:
        return self._client is not None

    def record_generation(
        self,
        *,
        name: str,
        model: str,
        input_data: Any,
        output_data: Any,
        prompt_tokens: int,
        completion_tokens: int,
        metadata: dict[str, Any] | None = None,
    ) -> None:
        if self._client is None:
            return
        trace_id = get_current_trace_id()
        try:
            lf_trace = self._client.trace(id=trace_id, name=name, metadata=metadata or {})
            lf_trace.generation(
                name=f"{name}.llm",
                model=model,
                input=input_data,
                output=output_data,
                usage={
                    "input": prompt_tokens,
                    "output": completion_tokens,
                    "total": prompt_tokens + completion_tokens,
                },
            )
        except Exception as exc:  # noqa: BLE001
            logger.warning("Langfuse trace recording failed (fail-open): %s", exc)

    def flush(self) -> None:
        if self._client is not None:
            try:
                self._client.flush()
            except Exception as exc:  # noqa: BLE001
                logger.warning("Langfuse flush failed: %s", exc)
