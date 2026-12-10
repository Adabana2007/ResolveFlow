"""DashScope gte-rerank-v2 async client with fail-open degradation to RRF ordering."""

from __future__ import annotations

import logging
from dataclasses import dataclass

import httpx

from ai_service.core.config import Settings

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class RerankItem:
    """Reranked candidate index and relevance score."""

    index: int
    relevance_score: float


class RerankClient:
    """Calls DashScope gte-rerank-v2 REST API; falls back cleanly on transient errors."""

    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        self._http = httpx.AsyncClient(timeout=httpx.Timeout(8.0, connect=3.0))

    async def rerank(
        self,
        *,
        query: str,
        documents: list[str],
        top_n: int,
    ) -> list[RerankItem] | None:
        """Return reranked indices or None when reranker is unconfigured or transiently fails."""
        if not documents or not self._settings.has_real_dashscope_key:
            return None

        payload = {
            "model": self._settings.rerank_model,
            "input": {
                "query": query,
                "documents": documents,
            },
            "parameters": {
                "top_n": min(top_n, len(documents)),
                "return_documents": False,
            },
        }
        headers = {
            "Authorization": f"Bearer {self._settings.dashscope_api_key}",
            "Content-Type": "application/json",
        }

        try:
            resp = await self._http.post(
                self._settings.dashscope_rerank_url,
                json=payload,
                headers=headers,
            )
            resp.raise_for_status()
            body = resp.json()
            results = (body.get("output") or {}).get("results") or []
            return [
                RerankItem(
                    index=int(item["index"]),
                    relevance_score=float(item["relevance_score"]),
                )
                for item in results
            ]
        except Exception as exc:  # noqa: BLE001
            # 精排失败降级保留 RRF 融合顺序：避免辅助精排服务抖动拖垮核心诊断与检索链路。
            logger.warning("DashScope rerank failed, falling back to RRF ordering: %s", exc)
            return None

    async def close(self) -> None:
        await self._http.aclose()
