"""Read-only HTTP client calling Java /internal/mcp/* endpoints with server-injected identity."""

from __future__ import annotations

from typing import Any

import httpx

from ai_service.core.config import Settings
from ai_service.core.tracing import get_current_trace_id


class JavaInternalReadOnlyClient:
    """Calls Java /internal/mcp/* read-only endpoints with 3s timeout and X-Internal-Token."""

    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        self._http = httpx.AsyncClient(
            base_url=settings.java_internal_base_url,
            timeout=httpx.Timeout(3.0, connect=2.0),
        )

    def _headers(self, tenant_id: str) -> dict[str, str]:
        trace_id = get_current_trace_id()
        traceparent = f"00-{trace_id}-0000000000000001-01" if len(trace_id) == 32 else ""
        headers = {
            "X-Internal-Token": self._settings.ai_internal_token,
            "X-Tenant-Id": tenant_id,
        }
        if traceparent:
            headers["traceparent"] = traceparent
        return headers

    async def get_customer_tickets(
        self,
        *,
        tenant_id: str,
        customer_id: int,
        limit: int = 5,
    ) -> dict[str, Any]:
        resp = await self._http.get(
            f"/internal/mcp/customers/{customer_id}/tickets",
            params={"limit": max(1, min(limit, 20))},
            headers=self._headers(tenant_id),
        )
        resp.raise_for_status()
        return dict(resp.json())

    async def get_customer_account(
        self,
        *,
        tenant_id: str,
        customer_id: int,
    ) -> dict[str, Any]:
        resp = await self._http.get(
            f"/internal/mcp/customers/{customer_id}/account",
            headers=self._headers(tenant_id),
        )
        resp.raise_for_status()
        return dict(resp.json())

    async def get_services_health(
        self,
        *,
        tenant_id: str,
        service_name: str | None = None,
    ) -> dict[str, Any]:
        params = {"serviceName": service_name} if service_name else None
        resp = await self._http.get(
            "/internal/mcp/services/health",
            params=params,
            headers=self._headers(tenant_id),
        )
        resp.raise_for_status()
        return dict(resp.json())

    async def close(self) -> None:
        await self._http.aclose()
