"""Health check endpoint reporting Milvus and observability readiness."""

from __future__ import annotations

from fastapi import APIRouter, Depends

from ai_service.core.container import AppContainer, get_container
from ai_service.schemas.common import HealthResponse

router = APIRouter()


@router.get("/healthz", response_model=HealthResponse, response_model_by_alias=True)
async def healthz(container: AppContainer = Depends(get_container)) -> HealthResponse:
    milvus_ok = container.milvus_store.ping()
    deps = {
        "milvus": "ok" if milvus_ok else "unavailable",
        "dashscope": "configured" if container.settings.has_real_dashscope_key else "unconfigured",
        "langfuse": "enabled" if container.observer.enabled else "disabled",
    }
    return HealthResponse(
        status="ok" if milvus_ok else "degraded",
        dependencies=deps,
    )
