"""FastAPI application entrypoint wiring middleware, exception handlers, and v1 routes."""

from __future__ import annotations

from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI

from ai_service.api.v1 import approval, diagnose_sse, evolve, health, kb, triage
from ai_service.core.config import Settings, get_settings
from ai_service.core.container import AppContainer, build_container
from ai_service.core.errors import register_exception_handlers
from ai_service.core.tracing import TraceparentMiddleware, init_telemetry


def create_app(
    *,
    settings: Settings | None = None,
    container_override: AppContainer | None = None,
) -> FastAPI:
    """Create configured FastAPI app; accepts container_override for isolated testing."""
    effective_settings = settings or get_settings()
    init_telemetry(effective_settings.service_name)

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        container = container_override or build_container(effective_settings)
        await container.startup()
        app.state.container = container
        try:
            yield
        finally:
            if container_override is None:
                await container.close()

    app = FastAPI(
        title="ResolveFlow AI Data Plane",
        version="1.0.0",
        lifespan=lifespan,
    )
    if container_override is not None:
        app.state.container = container_override
    app.add_middleware(TraceparentMiddleware)
    register_exception_handlers(app)

    app.include_router(health.router)
    app.include_router(kb.router)
    app.include_router(triage.router)
    app.include_router(diagnose_sse.router)
    app.include_router(approval.router)
    app.include_router(evolve.router)
    return app


app = create_app()
