"""DashScope text-embedding-v3 (1024-dim) async client with batching and explicit error mapping."""

from __future__ import annotations

import time
from dataclasses import dataclass

from openai import APIConnectionError, APIStatusError, APITimeoutError, AsyncOpenAI

from ai_service.core.config import Settings
from ai_service.core.errors import AiServiceError

_DASHSCOPE_MAX_EMBED_BATCH = 10


@dataclass(frozen=True)
class EmbeddingResult:
    """Batch dense embedding vectors paired with token and latency stats."""

    vectors: list[list[float]]
    model_name: str
    total_tokens: int
    latency_ms: int


class EmbeddingClient:
    """Calls DashScope OpenAI-compatible embeddings API in 10-item batches."""

    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        self._client = AsyncOpenAI(
            api_key=settings.dashscope_api_key,
            base_url=settings.dashscope_base_url,
            timeout=settings.llm_timeout_seconds,
            max_retries=1,
        )

    async def embed_texts(self, texts: list[str]) -> EmbeddingResult:
        if not texts:
            return EmbeddingResult(
                vectors=[],
                model_name=self._settings.embedding_model,
                total_tokens=0,
                latency_ms=0,
            )

        if not self._settings.has_real_dashscope_key:
            raise AiServiceError(
                status_code=503,
                error_code="AI_MODEL_KEY_NOT_CONFIGURED",
                error_message="DASHSCOPE_API_KEY is missing or still set to placeholder",
                user_message="模型服务密钥尚未配置",
                retryable=False,
            )

        started = time.perf_counter()
        all_vectors: list[list[float]] = []
        total_tokens = 0

        try:
            # 百炼 text-embedding-v3 单次批大小上限为 10：分批请求防止长文档切块触发 400 限额错误。
            for i in range(0, len(texts), _DASHSCOPE_MAX_EMBED_BATCH):
                batch = texts[i : i + _DASHSCOPE_MAX_EMBED_BATCH]
                resp = await self._client.embeddings.create(
                    model=self._settings.embedding_model,
                    input=batch,
                    dimensions=self._settings.embedding_dimensions,
                )
                ordered = sorted(resp.data, key=lambda item: item.index)
                all_vectors.extend([item.embedding for item in ordered])
                if resp.usage is not None:
                    total_tokens += int(resp.usage.total_tokens or 0)
        except APITimeoutError as exc:
            raise AiServiceError(
                status_code=504,
                error_code="AI_UPSTREAM_TIMEOUT",
                error_message=f"Embedding API timed out: {exc}",
                user_message="向量化服务响应超时",
                retryable=True,
            ) from exc
        except (APIConnectionError, APIStatusError) as exc:
            raise AiServiceError(
                status_code=502,
                error_code="AI_UPSTREAM_ERROR",
                error_message=f"Embedding API failed: {exc}",
                user_message="向量化服务暂时不可用",
                retryable=True,
            ) from exc

        latency_ms = int((time.perf_counter() - started) * 1000)
        return EmbeddingResult(
            vectors=all_vectors,
            model_name=self._settings.embedding_model,
            total_tokens=total_tokens,
            latency_ms=latency_ms,
        )

    async def close(self) -> None:
        await self._client.close()
