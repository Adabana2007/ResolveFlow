"""DashScope OpenAI-compatible async LLM client with structured JSON parsing and Langfuse hooks."""

from __future__ import annotations

import json
import time
from dataclasses import dataclass
from typing import Any

from openai import APIConnectionError, APIStatusError, APITimeoutError, AsyncOpenAI

from ai_service.core.config import Settings
from ai_service.core.errors import AiServiceError
from ai_service.core.tracing import LangfuseObserver


@dataclass(frozen=True)
class LlmJsonResult:
    """Parsed JSON object plus exact token usage and latency metadata."""

    data: dict[str, Any]
    model_name: str
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int
    latency_ms: int


class LlmClient:
    """Invokes DashScope Qwen chat models and records telemetry to Langfuse."""

    def __init__(self, settings: Settings, observer: LangfuseObserver) -> None:
        self._settings = settings
        self._observer = observer
        self._client = AsyncOpenAI(
            api_key=settings.dashscope_api_key,
            base_url=settings.dashscope_base_url,
            timeout=settings.llm_timeout_seconds,
            max_retries=1,
        )

    async def complete_json(
        self,
        *,
        scene: str,
        model_name: str,
        system_prompt: str,
        user_prompt: str,
        temperature: float = 0.1,
    ) -> LlmJsonResult:
        if not self._settings.has_real_dashscope_key:
            raise AiServiceError(
                status_code=503,
                error_code="AI_MODEL_KEY_NOT_CONFIGURED",
                error_message="DASHSCOPE_API_KEY is missing or still set to placeholder",
                user_message="模型服务密钥尚未配置",
                retryable=False,
            )

        started = time.perf_counter()
        messages = [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ]
        try:
            resp = await self._client.chat.completions.create(
                model=model_name,
                messages=messages,
                temperature=temperature,
                response_format={"type": "json_object"},
            )
        except APITimeoutError as exc:
            raise AiServiceError(
                status_code=504,
                error_code="AI_UPSTREAM_TIMEOUT",
                error_message=f"LLM timeout for scene={scene}: {exc}",
                user_message="AI 推理超时，请稍后重试",
                retryable=True,
            ) from exc
        except (APIConnectionError, APIStatusError) as exc:
            raise AiServiceError(
                status_code=502,
                error_code="AI_UPSTREAM_ERROR",
                error_message=f"LLM upstream failure for scene={scene}: {exc}",
                user_message="上游大模型服务异常",
                retryable=True,
            ) from exc

        latency_ms = int((time.perf_counter() - started) * 1000)
        raw_content = (resp.choices[0].message.content or "").strip()
        try:
            parsed = json.loads(raw_content)
            if not isinstance(parsed, dict):
                raise ValueError("Top-level LLM JSON output must be an object")
        except (json.JSONDecodeError, ValueError) as exc:
            raise AiServiceError(
                status_code=502,
                error_code="AI_INVALID_JSON_OUTPUT",
                error_message=f"Model returned non-JSON payload for scene={scene}: {exc}",
                user_message="AI 结构化输出解析失败",
                retryable=True,
            ) from exc

        prompt_tokens = int(resp.usage.prompt_tokens) if resp.usage else 0
        completion_tokens = int(resp.usage.completion_tokens) if resp.usage else 0
        total_tokens = int(resp.usage.total_tokens) if resp.usage else (
            prompt_tokens + completion_tokens
        )

        self._observer.record_generation(
            name=scene,
            model=model_name,
            input_data={"system": system_prompt, "user": user_prompt},
            output_data=parsed,
            prompt_tokens=prompt_tokens,
            completion_tokens=completion_tokens,
            metadata={"latencyMs": latency_ms},
        )
        return LlmJsonResult(
            data=parsed,
            model_name=model_name,
            prompt_tokens=prompt_tokens,
            completion_tokens=completion_tokens,
            total_tokens=total_tokens,
            latency_ms=latency_ms,
        )

    async def close(self) -> None:
        await self._client.close()
