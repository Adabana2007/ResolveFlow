"""Unit tests for Phase 4 PII redaction, dedup thresholds, value gate, and double redaction."""

from __future__ import annotations

import pytest

from ai_service.agent.evolve_graph import (
    EvolveState,
    EvolveWorkflow,
    SopExtractionResult,
    classify_dedup_action,
)
from ai_service.agent.pii import redact_pii
from ai_service.core.config import Settings
from ai_service.schemas.diagnose import TicketMessageItem
from ai_service.schemas.evolve import EvolveSopRequest, StructuredSop


def test_pii_redaction_strips_all_sensitive_patterns_and_keeps_loopback() -> None:
    raw = (
        "客户手机号 13812345678，邮箱 alice.dev@example.com，身份证 11010119900101123X，"
        "银行卡 6222021234567890123，订单号 ORD-2026121099，商户号 MCH_88990011，"
        "密钥 sk-prodSecretKey123456，令牌 Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9."
        "eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U，"
        "来源内网 IP 10.24.88.19，但本地回环 127.0.0.1 与 0.0.0.0 应保留用于排查。"
    )
    cleaned, hits = redact_pii(raw)

    assert hits >= 9
    for leaked in (
        "13812345678",
        "alice.dev@example.com",
        "11010119900101123X",
        "6222021234567890123",
        "ORD-2026121099",
        "MCH_88990011",
        "sk-prodSecretKey123456",
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9",
        "10.24.88.19",
    ):
        assert leaked not in cleaned, f"Sensitive token leaked: {leaked}"

    assert "[PHONE_REDACTED]" in cleaned
    assert "[EMAIL_REDACTED]" in cleaned
    assert "[ID_REDACTED]" in cleaned
    assert "[ACCOUNT_REDACTED]" in cleaned
    assert "[ORDER_ID_REDACTED]" in cleaned
    assert "[SECRET_REDACTED]" in cleaned
    assert "[JWT_REDACTED]" in cleaned
    assert "[IP_REDACTED]" in cleaned
    assert "127.0.0.1" in cleaned
    assert "0.0.0.0" in cleaned


def test_classify_dedup_action_boundaries() -> None:
    assert classify_dedup_action(0.0) == "NEW"
    assert classify_dedup_action(0.7799) == "NEW"
    assert classify_dedup_action(0.78) == "UPDATE"
    assert classify_dedup_action(0.85) == "UPDATE"
    assert classify_dedup_action(0.92) == "UPDATE"
    assert classify_dedup_action(0.9201) == "DUPLICATE"
    assert classify_dedup_action(0.99) == "DUPLICATE"


@pytest.mark.asyncio
async def test_value_gate_skips_noise_ticket_without_calling_extractor() -> None:
    extractor_called = False

    async def should_not_be_called(_: EvolveState) -> SopExtractionResult:
        nonlocal extractor_called
        extractor_called = True
        raise AssertionError("Extractor must not run when value gate rejects ticket")

    workflow = EvolveWorkflow(
        settings=Settings(),
        llm_client=None,  # type: ignore[arg-type]
        embedding_client=None,  # type: ignore[arg-type]
        milvus_store=None,  # type: ignore[arg-type]
        extractor=should_not_be_called,
    )

    noise_req = EvolveSopRequest(
        tenant_id="1",
        ticket_id=9001,
        ticket_no="RF-2026-9001",
        skill_group_code="INFRA_DEPLOY",
        title="测试工单：服务偶发抖动",
        description="刚才页面刷新卡了一下，随后重启好了，疑似误报。",
        comments=[
            TicketMessageItem(
                author_role="L1_AGENT",
                visibility="PUBLIC",
                content="重启好了，先关单观察",
                create_time="2026-12-10T10:00:00Z",
            )
        ],
    )
    res = await workflow.run(noise_req)

    assert res["worth_saving"] is False
    assert res["dedup_action"] == "SKIPPED"
    assert res["total_tokens"] == 0
    assert extractor_called is False


@pytest.mark.asyncio
async def test_double_pii_redaction_strips_llm_output_leaks() -> None:
    async def leaky_extractor(state: EvolveState) -> SopExtractionResult:
        assert "13900001111" not in state["redacted_description"]
        # 模拟模型意外输出敏感邮箱/手机号，验证二次脱敏兜底
        return SopExtractionResult(
            sop=StructuredSop(
                title="ERR_GW_50211 网关连接池耗尽排查",
                symptom="调用方 13988887777 反馈超时，联系 ops@corp.test 排查",
                root_cause="上游节点 172.16.8.9 存活探针失败未摘除",
                troubleshooting_steps=["核查订单 ORD-99887766 日志", "调大连接池 maxConnections"],
                resolution="启用主动健康检查并回滚错误配置",
                error_codes=["ERR_GW_50211"],
                suggested_acl_tags=["GROUP:API_BACKEND"],
            ),
            model_name="mock-evolve",
            prompt_tokens=120,
            completion_tokens=80,
            total_tokens=200,
            latency_ms=15,
        )

    class FailingEmbedder:
        async def embed_texts(self, texts: list[str]) -> object:
            raise RuntimeError("offline unit test")

    workflow = EvolveWorkflow(
        settings=Settings(),
        llm_client=None,  # type: ignore[arg-type]
        embedding_client=FailingEmbedder(),  # type: ignore[arg-type]
        milvus_store=None,  # type: ignore[arg-type]
        extractor=leaky_extractor,
    )

    req = EvolveSopRequest(
        tenant_id="1",
        ticket_id=9002,
        ticket_no="RF-2026-9002",
        skill_group_code="API_BACKEND",
        title="ERR_GW_50211 网关连接池耗尽导致 502",
        description="客户 13900001111 在高峰期触发 ERR_GW_50211，网关线程池持续打满无法建连。",
        error_log="ERROR ERR_GW_50211 upstream timeout host=10.0.12.55",
        comments=[
            TicketMessageItem(
                author_role="L2_EXPERT",
                visibility="INTERNAL",
                content="定位到后端节点半开连接未释放，调优 idleTimeout 与主动摘除策略后恢复正常。",
                create_time="2026-12-10T10:05:00Z",
            )
        ],
    )
    res = await workflow.run(req)

    assert res["worth_saving"] is True
    assert res["dedup_action"] == "NEW"
    sop = res["structured_sop"]
    assert sop is not None
    serialized = str(sop)
    for leaked in ("13988887777", "ops@corp.test", "172.16.8.9", "ORD-99887766", "13900001111"):
        assert leaked not in serialized
    assert sop["piiRedactedCount"] >= 6


def test_kb_archive_endpoint_deletes_milvus_chunks() -> None:
    from fastapi.testclient import TestClient

    from ai_service.core.container import get_container
    from ai_service.main import app

    captured: dict[str, object] = {}

    class StubMilvusStore:
        def delete_article_chunks(self, *, tenant_id: str, article_id: int) -> int:
            captured["tenant_id"] = tenant_id
            captured["article_id"] = article_id
            return 4

    class StubContainer:
        milvus_store = StubMilvusStore()
        settings = Settings()

    app.dependency_overrides[get_container] = lambda: StubContainer()
    try:
        client = TestClient(app)
        token = Settings().ai_internal_token
        resp = client.post(
            "/v1/ai/kb/archive",
            json={"tenantId": "1", "articleId": 42},
            headers={"X-Internal-Token": token},
        )
        assert resp.status_code == 200
        assert resp.json() == {"articleId": 42, "deletedChunkCount": 4}
        assert captured == {"tenant_id": "1", "article_id": 42}
    finally:
        app.dependency_overrides.pop(get_container, None)
