"""Unit and contract tests for ai-service Phase 2 components."""

from __future__ import annotations

from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from ai_service.api.v1.triage import extract_error_codes
from ai_service.core.config import Settings
from ai_service.core.tracing import parse_trace_id_from_header
from ai_service.main import create_app
from ai_service.rag.chunker import ParentChildChunker
from ai_service.rag.citation import CitationRegistry
from ai_service.rag.milvus_store import build_acl_filter_expr
from ai_service.schemas.kb import KbSearchResultItem


def test_architectural_boundary_no_postgres_driver_in_pyproject() -> None:
    pyproject = (Path(__file__).resolve().parents[2] / "pyproject.toml").read_text(encoding="utf-8")
    forbidden = ["psycopg", "asyncpg", "sqlalchemy", "pg8000", "alembic"]
    for dep in forbidden:
        assert dep not in pyproject.lower(), f"Forbidden PG dependency found: {dep}"


def test_parent_child_chunker_deterministic_ids_and_title_preservation() -> None:
    chunker = ParentChildChunker(parent_max_chars=400, child_max_chars=140, child_overlap=30)
    content = (
        "# 支付回调超时\n\n"
        "## 现象\n"
        "网关日志记录 ERR_PAY_50402 超时超过 5000ms，大量回调积压。\n\n"
        "## 解决步骤\n"
        "1. 确认支付通道 P99 延迟。\n"
        "2. 异步落本地队列并立即返回 200 OK。\n"
        "3. 对滞留订单执行幂等对账补单。"
    )
    parent_count, chunks_a = chunker.chunk_document(
        article_id=101,
        version=1,
        title="支付回调超时（ERR_PAY_50402）",
        content_md=content,
    )
    _, chunks_b = chunker.chunk_document(
        article_id=101,
        version=1,
        title="支付回调超时（ERR_PAY_50402）",
        content_md=content,
    )
    assert parent_count >= 2
    assert len(chunks_a) >= parent_count
    assert [c.chunk_id for c in chunks_a] == [c.chunk_id for c in chunks_b]
    for chunk in chunks_a:
        assert len(chunk.chunk_id) == 32
        assert len(chunk.parent_id) == 32
        assert "ERR_PAY_50402" in chunk.child_content or "支付回调超时" in chunk.child_content


def test_acl_filter_builder_and_injection_guard() -> None:
    expr = build_acl_filter_expr(
        tenant_id="1",
        allowed_acl_tags=["PUBLIC", "GROUP:PAYMENT_BILLING"],
        doc_type="SOP_MANUAL",
    )
    assert expr == (
        'tenant_id == "1" and is_active == true '
        'and array_contains_any(acl_tags, ["PUBLIC", "GROUP:PAYMENT_BILLING"]) '
        'and doc_type == "SOP_MANUAL"'
    )

    with pytest.raises(ValueError):
        build_acl_filter_expr(tenant_id='1" or 1==1', allowed_acl_tags=["PUBLIC"])
    with pytest.raises(ValueError):
        build_acl_filter_expr(tenant_id="1", allowed_acl_tags=[])


def test_citation_registry_resolves_valid_and_detects_hallucinated_refs() -> None:
    items = [
        KbSearchResultItem(
            ref_id="S1",
            chunk_id="c1",
            parent_id="p1",
            article_id=10,
            doc_type="SOP_MANUAL",
            version=1,
            title="支付超时 SOP",
            child_snippet="ERR_PAY_50402",
            parent_context="完整父块内容 ERR_PAY_50402",
            score=0.92,
            acl_tags=["GROUP:PAYMENT_BILLING"],
        ),
        KbSearchResultItem(
            ref_id="S2",
            chunk_id="c2",
            parent_id="p2",
            article_id=11,
            doc_type="RESOLVED_TICKET",
            version=1,
            title="历史工单",
            child_snippet="补单流程",
            parent_context="完整历史工单补单流程",
            score=0.81,
            acl_tags=["PUBLIC"],
        ),
    ]
    registry = CitationRegistry(items)
    answer = "根据 [S1] 排查回调耗时，并参考 [S99]（幻觉引用）与 [S1] 重复提及。"
    cited = registry.resolve_cited_items(answer)
    assert [c.ref_id for c in cited] == ["S1"]
    assert registry.find_invalid_citations(answer) == ["S99"]


def test_traceparent_and_error_code_extraction() -> None:
    tp = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
    assert parse_trace_id_from_header(tp) == "4bf92f3577b34da6a3ce929d0e0e4736"

    codes = extract_error_codes(
        "报错 ERR_PAY_50402",
        "PG SQLSTATE 25P02 异常",
        "ERR_PAY_50402 重复",
    )
    assert codes == ["ERR_PAY_50402", "SQLSTATE 25P02"]


def test_fastapi_internal_token_guard_and_422_non_retryable_envelope() -> None:
    settings = Settings(ai_internal_token="unit-test-secret")
    app = create_app(settings=settings)
    with TestClient(app) as client:
        # Missing token -> 401 with camelCase ErrorResponse
        unauth = client.post("/v1/ai/triage", json={})
        assert unauth.status_code == 401
        body_401 = unauth.json()
        assert body_401["errorCode"] == "AI_UNAUTHORIZED"
        assert body_401["retryable"] is False

        # Valid token + invalid schema -> 422 with retryable=False and W3C traceId echoed
        tp = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01"
        bad = client.post(
            "/v1/ai/triage",
            headers={"X-Internal-Token": "unit-test-secret", "traceparent": tp},
            json={"ticketId": "not-an-int"},
        )
        assert bad.status_code == 422
        body_422 = bad.json()
        assert body_422["errorCode"] == "AI_VALIDATION_ERROR"
        assert body_422["retryable"] is False
        assert body_422["traceId"] == "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        assert bad.headers["X-Trace-Id"] == "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
