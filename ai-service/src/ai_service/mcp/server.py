"""FastMCP read-only tool server where tenant_id/operator_id are injected server-side only."""

from __future__ import annotations

from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
from typing import Any

from fastmcp import FastMCP

from ai_service.clients.java_internal import JavaInternalReadOnlyClient


@dataclass(frozen=True)
class McpIdentityContext:
    """Trusted server-side identity context never exposed in LLM tool parameter schemas."""

    tenant_id: str
    operator_id: int
    role: str


_MCP_IDENTITY_CTX: ContextVar[McpIdentityContext | None] = ContextVar(
    "mcp_identity_ctx",
    default=None,
)


@contextmanager
def bind_mcp_identity(identity: McpIdentityContext):
    """Bind authoritative tenant/operator context for the duration of an MCP tool call."""
    token = _MCP_IDENTITY_CTX.set(identity)
    try:
        yield
    finally:
        _MCP_IDENTITY_CTX.reset(token)


def _require_identity() -> McpIdentityContext:
    ctx = _MCP_IDENTITY_CTX.get()
    if ctx is None:
        raise RuntimeError("MCP server-side identity context is missing")
    return ctx


def create_readonly_mcp_server(java_client: JavaInternalReadOnlyClient) -> FastMCP:
    """Create FastMCP server registering 3 read-only business tools without identity params."""
    mcp = FastMCP(
        name="resolveflow-readonly-mcp",
        instructions="Read-only business tools for ResolveFlow ticket diagnosis.",
        strict_input_validation=True,
    )

    @mcp.tool(
        name="get_customer_tickets",
        description="只读查询指定客户在当前租户下的近期历史工单列表。",
    )
    async def get_customer_tickets(customer_id: int, limit: int = 5) -> dict[str, Any]:
        # tenant_id 严格从服务端 ContextVar 注入，绝不接受 LLM 传入，防提示词注入跨租户越权。
        identity = _require_identity()
        return await java_client.get_customer_tickets(
            tenant_id=identity.tenant_id,
            customer_id=customer_id,
            limit=limit,
        )

    @mcp.tool(
        name="get_customer_account",
        description="只读查询指定客户在当前租户下的脱敏账号等级与活跃工单数。",
    )
    async def get_customer_account(customer_id: int) -> dict[str, Any]:
        identity = _require_identity()
        return await java_client.get_customer_account(
            tenant_id=identity.tenant_id,
            customer_id=customer_id,
        )

    @mcp.tool(
        name="get_services_health",
        description="只读查询平台核心微服务实时健康状态、P99 延迟与错误率。",
    )
    async def get_services_health(service_name: str | None = None) -> dict[str, Any]:
        identity = _require_identity()
        return await java_client.get_services_health(
            tenant_id=identity.tenant_id,
            service_name=service_name,
        )

    return mcp
