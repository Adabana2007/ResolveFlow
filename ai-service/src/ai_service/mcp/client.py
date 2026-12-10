"""FastMCP client wrapper invoking read-only tools with server-side identity binding and timing."""

from __future__ import annotations

import json
import logging
import time
from dataclasses import dataclass
from typing import Any

from fastmcp import Client, FastMCP

from ai_service.mcp.server import McpIdentityContext, bind_mcp_identity

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class McpToolExecutionResult:
    """Normalized MCP tool invocation outcome for SSE tool events and Agent synthesis."""

    tool_name: str
    status: str
    payload: dict[str, Any]
    summary: str
    latency_ms: int


class ReadOnlyMcpClient:
    """Executes tools against the FastMCP server via MCP protocol with fail-open fault isolation."""

    def __init__(self, mcp_server: FastMCP) -> None:
        self._mcp_server = mcp_server

    async def list_tool_schemas(self) -> list[dict[str, Any]]:
        """Inspect MCP-exposed tool schemas (used by tests to assert zero identity leak)."""
        async with Client(self._mcp_server, timeout=5.0) as client:
            tools = await client.list_tools()
            return [
                {
                    "name": tool.name,
                    "inputSchema": getattr(tool, "input_schema", None)
                    or getattr(tool, "inputSchema", {}),
                }
                for tool in tools
            ]

    async def call_readonly_tool(
        self,
        *,
        identity: McpIdentityContext,
        tool_name: str,
        arguments: dict[str, Any],
    ) -> McpToolExecutionResult:
        started = time.perf_counter()
        try:
            with bind_mcp_identity(identity):
                async with Client(self._mcp_server, timeout=4.0) as client:
                    result = await client.call_tool(tool_name, arguments)

            parsed = _extract_result_dict(result)
            latency_ms = int((time.perf_counter() - started) * 1000)
            return McpToolExecutionResult(
                tool_name=tool_name,
                status="success",
                payload=parsed,
                summary=_summarize_tool_payload(tool_name, parsed),
                latency_ms=latency_ms,
            )
        except Exception as exc:  # noqa: BLE001
            latency_ms = int((time.perf_counter() - started) * 1000)
            logger.warning("FastMCP tool '%s' failed (fail-open): %s", tool_name, exc)
            return McpToolExecutionResult(
                tool_name=tool_name,
                status="failed",
                payload={"error": str(exc)},
                summary=f"工具 {tool_name} 暂不可用，已降级忽略",
                latency_ms=latency_ms,
            )


def _extract_result_dict(call_result: Any) -> dict[str, Any]:
    if hasattr(call_result, "data") and isinstance(call_result.data, dict):
        return call_result.data
    content = getattr(call_result, "content", None) or []
    for block in content:
        text = getattr(block, "text", None)
        if text:
            try:
                loaded = json.loads(text)
                if isinstance(loaded, dict):
                    return loaded
            except json.JSONDecodeError:
                return {"raw": text}
    return {}


def _summarize_tool_payload(tool_name: str, payload: dict[str, Any]) -> str:
    if tool_name == "get_customer_account":
        tier = payload.get("customerTier", "UNKNOWN")
        open_cnt = payload.get("openTicketCount", 0)
        return f"客户等级={tier}，当前活跃工单={open_cnt}"
    if tool_name == "get_customer_tickets":
        tickets = payload.get("tickets") or []
        return f"查到客户近期历史工单 {len(tickets)} 条"
    if tool_name == "get_services_health":
        services = payload.get("services") or []
        degraded = [s.get("serviceName") for s in services if s.get("status") != "HEALTHY"]
        if degraded:
            return f"检测到异常服务：{', '.join(str(x) for x in degraded)}"
        return f"共检查 {len(services)} 个核心服务，全部健康"
    return "工具查询完成"
