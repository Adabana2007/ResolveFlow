"""Live Phase 3 integration test: FastMCP schema isolation, Redis 8 AsyncRedisSaver, SSE & HITL."""

from __future__ import annotations

import json
import threading
import uuid
from http.server import BaseHTTPRequestHandler, HTTPServer
from typing import Any

import httpx
import pytest

from ai_service.agent.diagnose_graph import DiagnoseState, SynthesisOutput
from ai_service.core.config import Settings
from ai_service.core.container import build_container
from ai_service.main import create_app


class _FakeJavaMcpServer:
    """In-process HTTP server mimicking Java /internal/mcp/* read-only endpoints."""

    def __init__(self, expected_token: str) -> None:
        self.expected_token = expected_token
        self.captured_tenant_headers: list[str] = []

        parent = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
                return

            def do_GET(self) -> None:  # noqa: N802
                token = self.headers.get("X-Internal-Token")
                tenant_id = self.headers.get("X-Tenant-Id")
                if token != parent.expected_token or not tenant_id:
                    self.send_response(401)
                    self.end_headers()
                    return
                parent.captured_tenant_headers.append(tenant_id)

                if "/account" in self.path:
                    payload = {
                        "customerId": 1001,
                        "displayName": "VIP 商户",
                        "customerTier": "VIP",
                        "status": "ACTIVE",
                        "openTicketCount": 2,
                    }
                elif "/tickets" in self.path:
                    payload = {
                        "customerId": 1001,
                        "tickets": [
                            {
                                "ticketId": 501,
                                "ticketNo": "RF-20261210-AAA111",
                                "title": "支付回调超时",
                                "status": "RESOLVED",
                                "priority": "P1",
                                "skillGroupCode": "PAYMENT_BILLING",
                                "createTime": "2026-12-09T10:00:00Z",
                            }
                        ],
                    }
                else:
                    payload = {
                        "services": [
                            {
                                "serviceName": "payment-gateway",
                                "status": "DEGRADED",
                                "errorRatePercent": 4.8,
                                "p99LatencyMs": 5420,
                                "incidentNote": "支付回调超时抖动",
                                "updatedAt": "2026-12-10T02:00:00Z",
                            }
                        ]
                    }

                raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

        self._server = HTTPServer(("127.0.0.1", 0), Handler)
        self.base_url = f"http://127.0.0.1:{self._server.server_address[1]}"
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    def start(self) -> None:
        self._thread.start()

    def stop(self) -> None:
        self._server.shutdown()
        self._server.server_close()


async def _deterministic_synthesizer(state: DiagnoseState) -> SynthesisOutput:
    return SynthesisOutput(
        diagnosis_text="结合 MCP 实时指标，VIP 商户受 payment-gateway 异常影响触发 ERR_PAY_50402。",
        reply_draft="您好，我们已定位到支付通道延迟波动，正在加急处理并安排补单。",
        high_risk_action=None,  # 由 detect_policy_high_risk 自动触发 ESCALATE_P0
        model_name="qwen-plus",
        prompt_tokens=220,
        completion_tokens=85,
        total_tokens=305,
        latency_ms=120,
    )


@pytest.mark.asyncio
async def test_fastmcp_zero_identity_schema_and_redis8_hitl_interrupt_resume() -> None:
    java_mcp = _FakeJavaMcpServer(expected_token="phase3-secret")
    java_mcp.start()

    settings = Settings(
        ai_internal_token="phase3-secret",
        java_internal_base_url=java_mcp.base_url,
    )
    container = build_container(
        settings,
        use_redis_checkpointer=True,
        synthesizer_override=_deterministic_synthesizer,
    )
    await container.startup()

    try:
        # 1. 验证真实 Redis 8 AsyncRedisSaver 已生效（未退回内存）
        assert container.checkpointer_backend == "redis"

        # 2. FastMCP 协议 Schema 安全审计：所有只读工具参数严禁包含 tenant_id / operator_id
        schemas = await container.mcp_client.list_tool_schemas()
        tool_names = {item["name"] for item in schemas}
        assert tool_names == {
            "get_customer_tickets",
            "get_customer_account",
            "get_services_health",
        }
        for schema in schemas:
            props = set((schema["inputSchema"].get("properties") or {}).keys())
            assert "tenant_id" not in props, f"tenant_id leaked to LLM schema: {schema}"
            assert "tenantId" not in props, f"tenantId leaked to LLM schema: {schema}"
            assert "operator_id" not in props, f"operator_id leaked to LLM schema: {schema}"

        # 3. 端到端 SSE 诊断流 -> 并行 RAG + MCP -> 触发 interrupt() 持久化到 Redis 8
        app = create_app(settings=settings, container_override=container)
        thread_id = f"phase3-hitl-{uuid.uuid4().hex[:10]}"
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            stream_resp = await client.post(
                "/v1/ai/diagnose/stream",
                headers={"X-Internal-Token": "phase3-secret"},
                json={
                    "threadId": thread_id,
                    "ticketId": 88,
                    "ticketNo": "RF-20261210-HITL01",
                    "customerId": 1001,
                    "title": "VIP 商户支付回调超时 ERR_PAY_50402",
                    "description": "大促高峰期回调延迟超过 5 秒",
                    "errorLog": "ERR_PAY_50402",
                    "priority": "P1",
                    "aclContext": {
                        "tenantId": "1",
                        "userId": 20,
                        "role": "L1_AGENT",
                        "skillGroupCodes": ["PAYMENT_BILLING"],
                        "allowedAclTags": ["PUBLIC", "GROUP:PAYMENT_BILLING"],
                    },
                },
            )
            assert stream_resp.status_code == 200
            raw_sse = stream_resp.text
            assert "event: step" in raw_sse
            assert "event: tool" in raw_sse
            assert "event: token" in raw_sse
            assert "event: interrupt" in raw_sse
            assert "ESCALATE_P0" in raw_sse
            assert "event: done" in raw_sse

            # 验证 3 次 FastMCP 调 Java 只读接口全部带上了服务端注入的 X-Tenant-Id=1
            assert java_mcp.captured_tenant_headers == ["1", "1", "1"]

            # 4. 通过 POST /v1/ai/approvals/{threadId}/resume 执行 Command(resume=...) 恢复工作流
            resume_resp = await client.post(
                f"/v1/ai/approvals/{thread_id}/resume",
                headers={"X-Internal-Token": "phase3-secret"},
                json={
                    "approvalTicketId": 77,
                    "decision": "APPROVED",
                    "approverId": 99,
                    "decisionComment": "批准升级 P0，立即拉通支付二线",
                    "aclContext": {
                        "tenantId": "1",
                        "userId": 99,
                        "role": "L2_EXPERT",
                        "skillGroupCodes": ["PAYMENT_BILLING"],
                        "allowedAclTags": ["PUBLIC", "GROUP:PAYMENT_BILLING", "EXPERT"],
                    },
                },
            )
            assert resume_resp.status_code == 200
            resume_body = resume_resp.json()
            assert resume_body["threadId"] == thread_id
            assert resume_body["status"] == "COMPLETED"
            assert "HITL 审批已通过" in resume_body["finalDiagnosis"]
            assert "ESCALATE_P0" in resume_body["finalDiagnosis"]

            # 5. 已完成线程不可重复恢复（返回 404 AI_THREAD_NOT_FOUND）
            dup_resume = await client.post(
                f"/v1/ai/approvals/{thread_id}/resume",
                headers={"X-Internal-Token": "phase3-secret"},
                json={
                    "approvalTicketId": 77,
                    "decision": "APPROVED",
                    "approverId": 99,
                    "aclContext": {
                        "tenantId": "1",
                        "userId": 99,
                        "role": "L2_EXPERT",
                        "skillGroupCodes": ["PAYMENT_BILLING"],
                        "allowedAclTags": ["PUBLIC", "GROUP:PAYMENT_BILLING", "EXPERT"],
                    },
                },
            )
            assert dup_resume.status_code == 404
            assert dup_resume.json()["errorCode"] == "AI_THREAD_NOT_FOUND"
    finally:
        await container.close()
        java_mcp.stop()
