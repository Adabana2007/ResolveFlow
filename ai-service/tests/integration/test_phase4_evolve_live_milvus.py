"""Live Milvus 2.6 integration test for Phase 4 knowledge self-evolution flywheel."""

from __future__ import annotations

import hashlib
import math
import uuid

import pytest
from fastapi.testclient import TestClient

from ai_service.agent.evolve_graph import EvolveState, EvolveWorkflow, SopExtractionResult
from ai_service.clients.embedding import EmbeddingResult
from ai_service.clients.rerank import RerankClient
from ai_service.core.config import Settings
from ai_service.core.container import AppContainer, get_container
from ai_service.main import app
from ai_service.rag.chunker import ParentChildChunker
from ai_service.rag.milvus_store import MilvusKbStore
from ai_service.rag.retriever import AclHybridRetriever
from ai_service.schemas.common import AclContext
from ai_service.schemas.diagnose import TicketMessageItem
from ai_service.schemas.evolve import EvolveSopRequest, StructuredSop
from ai_service.schemas.kb import KbSearchRequest


class _DeterministicTestEmbedder:
    """Deterministic 1024-dim trigram embedder for reproducible live Milvus cosine tests."""

    def __init__(self, dim: int = 1024) -> None:
        self._dim = dim

    async def embed_texts(self, texts: list[str]) -> EmbeddingResult:
        vectors: list[list[float]] = []
        for text in texts:
            vec = [0.0] * self._dim
            clean = text.lower().strip()
            for i in range(max(1, len(clean) - 2)):
                gram = clean[i : i + 3]
                digest = hashlib.blake2b(gram.encode("utf-8"), digest_size=4).digest()
                idx = int.from_bytes(digest, "big") % self._dim
                vec[idx] += 1.0
            norm = math.sqrt(sum(v * v for v in vec)) or 1.0
            vectors.append([v / norm for v in vec])
        return EmbeddingResult(
            vectors=vectors,
            model_name="deterministic-1024",
            total_tokens=0,
            latency_ms=1,
        )


@pytest.mark.asyncio
async def test_live_milvus_evolve_pii_dedup_publish_and_instant_recall() -> None:
    settings = Settings()
    collection_name = f"resolveflow_evolve_test_{uuid.uuid4().hex[:8]}"
    store = MilvusKbStore(settings, collection_name=collection_name)
    assert store.ping(), "Local Milvus 2.6 container must be running on 127.0.0.1:19530"

    embedder = _DeterministicTestEmbedder(dim=settings.embedding_dimensions)
    chunker = ParentChildChunker()
    reranker = RerankClient(Settings(dashscope_api_key="sk-placeholder-off"))
    retriever = AclHybridRetriever(
        store=store,
        embedding_client=embedder,  # type: ignore[arg-type]
        rerank_client=reranker,
    )

    async def deterministic_extractor(state: EvolveState) -> SopExtractionResult:
        req = state["request"]
        title = state["redacted_title"]
        desc = state["redacted_description"]
        comments = "\n".join(state.get("redacted_comments") or [])
        return SopExtractionResult(
            sop=StructuredSop(
                title=title,
                symptom=desc,
                root_cause=f"根因分析：{comments}",
                troubleshooting_steps=[
                    "检查 Kafka Consumer Group 消费位点与 Rebalance 日志",
                    "核对 max.poll.interval.ms 与单批处理耗时",
                ],
                resolution=f"解决方案：{comments}",
                error_codes=["ERR_MQ_REBALANCE_4091"],
                suggested_acl_tags=[f"GROUP:{req['skillGroupCode']}"],
            ),
            model_name="qwen-plus-test",
            prompt_tokens=210,
            completion_tokens=140,
            total_tokens=350,
            latency_ms=42,
        )

    workflow = EvolveWorkflow(
        settings=settings,
        llm_client=None,  # type: ignore[arg-type]
        embedding_client=embedder,  # type: ignore[arg-type]
        milvus_store=store,
        extractor=deterministic_extractor,
    )

    try:
        store.ensure_collection()

        # 1) 全新故障结单（含手机号/邮箱/密钥/IP/订单号）-> 脱敏 + 查重判定 NEW
        first_ticket = EvolveSopRequest(
            tenant_id="1",
            ticket_id=8801,
            ticket_no="RF-2026-8801",
            skill_group_code="INFRA_DEPLOY",
            title="ERR_MQ_REBALANCE_4091 消费组频繁重平衡导致消息堆积",
            description=(
                "值班同事 13800138000 (sre@acme.cn) 上报核心订单消费组在高峰期频繁触发 "
                "ERR_MQ_REBALANCE_4091，节点 10.88.12.34 出现 ORD-2026880101 积压，"
                "日志暴露临时密钥 sk-liveSecret998877。"
            ),
            error_log="ERR_MQ_REBALANCE_4091 CommitFailedException broker=10.88.12.34",
            comments=[
                TicketMessageItem(
                    author_role="L2_EXPERT",
                    visibility="INTERNAL",
                    content=(
                        "排查确认单次批量拉取 500 条耗时超过 max.poll.interval.ms，"
                        "下调 max.poll.records=100 并调大超时至 300s 后彻底恢复。"
                    ),
                    create_time="2026-12-10T10:10:00Z",
                )
            ],
        )
        first_result = await workflow.run(first_ticket)
        assert first_result["worth_saving"] is True
        assert first_result["dedup_action"] == "NEW"
        assert first_result["matched_article_id"] is None
        first_sop = first_result["structured_sop"]
        assert first_sop is not None
        assert first_sop["piiRedactedCount"] >= 5
        dumped_sop = str(first_sop)
        for secret in (
            "13800138000",
            "sre@acme.cn",
            "10.88.12.34",
            "ORD-2026880101",
            "sk-liveSecret998877",
        ):
            assert secret not in dumped_sop

        # 2) 专家采纳发布该新 SOP 到 Milvus（模拟 Java AfterCommit 调用 /v1/ai/kb/publish）
        published_article_id = 5501
        sop_md = (
            f"# {first_sop['title']}\n\n"
            f"## 现象\n{first_sop['symptom']}\n\n"
            f"## 根因\n{first_sop['rootCause']}\n\n"
            f"## 解决方案\n{first_sop['resolution']}\n"
        )
        _, chunks = chunker.chunk_document(
            article_id=published_article_id,
            version=1,
            title=first_sop["title"],
            content_md=sop_md,
        )
        emb = await embedder.embed_texts([c.child_content for c in chunks])
        store.publish_article_version(
            tenant_id="1",
            article_id=published_article_id,
            version=1,
            doc_type="SOP_MANUAL",
            title=first_sop["title"],
            acl_tags=["GROUP:INFRA_DEPLOY"],
            source_ticket_id=8801,
            chunks=chunks,
            dense_vectors=emb.vectors,
        )

        # 3) 发布后立刻提同类故障查询 -> 本技能组秒级召回该新 SOP，跨技能组严格零泄露
        infra_acl = AclContext(
            tenant_id="1",
            user_id=21,
            role="L1_AGENT",
            skill_group_codes=["INFRA_DEPLOY"],
            allowed_acl_tags=["PUBLIC", "GROUP:INFRA_DEPLOY"],
        )
        recall = await retriever.search(
            KbSearchRequest(
                query="ERR_MQ_REBALANCE_4091 消费组重平衡消息堆积",
                acl_context=infra_acl,
                top_k=3,
            )
        )
        assert recall.results, "Newly published SOP must be recalled immediately"
        assert recall.results[0].article_id == published_article_id

        pay_acl = AclContext(
            tenant_id="1",
            user_id=22,
            role="L1_AGENT",
            skill_group_codes=["PAYMENT_BILLING"],
            allowed_acl_tags=["PUBLIC", "GROUP:PAYMENT_BILLING"],
        )
        cross_recall = await retriever.search(
            KbSearchRequest(
                query="ERR_MQ_REBALANCE_4091 消费组重平衡消息堆积",
                acl_context=pay_acl,
                top_k=3,
            )
        )
        assert all(item.article_id != published_article_id for item in cross_recall.results)

        # 4) 再次关闭高度相似同类工单 -> Milvus 真实余弦查重命中 DUPLICATE/UPDATE 且关联 5501
        dup_ticket = EvolveSopRequest(
            tenant_id="1",
            ticket_id=8802,
            ticket_no="RF-2026-8802",
            skill_group_code="INFRA_DEPLOY",
            title="ERR_MQ_REBALANCE_4091 消费组频繁重平衡导致消息堆积",
            description=(
                "值班同事 13900139000 (ops@acme.cn) 上报核心订单消费组在高峰期频繁触发 "
                "ERR_MQ_REBALANCE_4091，节点 10.88.12.99 出现 ORD-2026880202 积压，"
                "日志暴露临时密钥 sk-liveSecret112233。"
            ),
            error_log="ERR_MQ_REBALANCE_4091 CommitFailedException broker=10.88.12.99",
            comments=[
                TicketMessageItem(
                    author_role="L2_EXPERT",
                    visibility="INTERNAL",
                    content=(
                        "排查确认单次批量拉取 500 条耗时超过 max.poll.interval.ms，"
                        "下调 max.poll.records=100 并调大超时至 300s 后彻底恢复。"
                    ),
                    create_time="2026-12-10T10:10:00Z",
                )
            ],
        )
        dup_result = await workflow.run(dup_ticket)
        assert dup_result["worth_saving"] is True
        assert dup_result["dedup_action"] in ("DUPLICATE", "UPDATE")
        assert dup_result["matched_article_id"] == published_article_id
        assert (dup_result["similarity_score"] or 0.0) >= 0.78

        # 5) 验证 HTTP API 契约（camelCase 字段 + X-Internal-Token 鉴权 + traceparent 透传）
        test_container = AppContainer.__new__(AppContainer)
        test_container.settings = settings
        test_container.evolve_workflow = workflow
        app.dependency_overrides[get_container] = lambda: test_container
        try:
            client = TestClient(app)
            payload = dup_ticket.model_dump(mode="json", by_alias=True)
            unauth = client.post("/v1/ai/evolve/sop", json=payload)
            assert unauth.status_code == 401

            resp = client.post(
                "/v1/ai/evolve/sop",
                json=payload,
                headers={
                    "X-Internal-Token": settings.ai_internal_token,
                    "traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                },
            )
            assert resp.status_code == 200
            body = resp.json()
            assert body["worthSaving"] is True
            assert body["matchedArticleId"] == published_article_id
            assert body["meta"]["traceId"] == "4bf92f3577b34da6a3ce929d0e0e4736"
        finally:
            app.dependency_overrides.clear()
    finally:
        await reranker.close()
        store.drop_collection()
        store.close()
