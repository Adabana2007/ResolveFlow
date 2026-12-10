"""Live Milvus 2.6 integration test for Pre-filter ACL zero-leak, Hybrid RAG, and versioning."""

from __future__ import annotations

import hashlib
import json
import math
import uuid
from pathlib import Path

import pytest

from ai_service.clients.embedding import EmbeddingResult
from ai_service.clients.rerank import RerankClient
from ai_service.core.config import Settings
from ai_service.rag.chunker import ParentChildChunker
from ai_service.rag.milvus_store import MilvusKbStore
from ai_service.rag.retriever import AclHybridRetriever
from ai_service.schemas.common import AclContext
from ai_service.schemas.kb import KbSearchRequest

SEED_DIR = Path(__file__).resolve().parents[2] / "knowledge" / "seed"


class DeterministicTestEmbedder:
    """Deterministic 1024-dim character-trigram embedder for offline Milvus 2.6 structural tests."""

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
async def test_live_milvus_acl_zero_leak_hybrid_search_and_atomic_versioning() -> None:
    settings = Settings()
    collection_name = f"resolveflow_kb_test_{uuid.uuid4().hex[:8]}"
    store = MilvusKbStore(settings, collection_name=collection_name)
    assert store.ping(), "Local Milvus 2.6 container must be running on 127.0.0.1:19530"

    embedder = DeterministicTestEmbedder(dim=settings.embedding_dimensions)
    reranker = RerankClient(Settings(dashscope_api_key="sk-placeholder-off"))
    chunker = ParentChildChunker()
    retriever = AclHybridRetriever(
        store=store,
        embedding_client=embedder,  # type: ignore[arg-type]
        rerank_client=reranker,
    )

    try:
        sops = json.loads((SEED_DIR / "sop_manuals.json").read_text(encoding="utf-8"))
        tickets = json.loads((SEED_DIR / "resolved_tickets.json").read_text(encoding="utf-8"))
        all_docs = sops + tickets
        assert len(all_docs) == 40

        for idx, doc in enumerate(all_docs, start=1):
            article_id = 2000 + idx
            _, chunks = chunker.chunk_document(
                article_id=article_id,
                version=1,
                title=doc["title"],
                content_md=doc["contentMd"],
            )
            emb = await embedder.embed_texts([c.child_content for c in chunks])
            store.publish_article_version(
                tenant_id="1",
                article_id=article_id,
                version=1,
                doc_type=doc["docType"],
                title=doc["title"],
                acl_tags=doc["aclTags"],
                source_ticket_id=article_id if doc["docType"] == "RESOLVED_TICKET" else None,
                chunks=chunks,
                dense_vectors=emb.vectors,
            )

        # 1. PAYMENT_BILLING L1 搜索本组报错码 ERR_PAY_50402 应精准召回支付文档
        pay_l1 = AclContext(
            tenant_id="1",
            user_id=10,
            role="L1_AGENT",
            skill_group_codes=["PAYMENT_BILLING"],
            allowed_acl_tags=["PUBLIC", "GROUP:PAYMENT_BILLING"],
        )
        pay_hit = await retriever.search(
            KbSearchRequest(query="ERR_PAY_50402 支付网关异步回调超时", acl_context=pay_l1, top_k=5)
        )
        assert pay_hit.results, "PAYMENT_BILLING L1 should recall ERR_PAY_50402 SOP"
        assert any(
            "ERR_PAY_50402" in r.title or "ERR_PAY_50402" in r.parent_context
            for r in pay_hit.results
        )
        for item in pay_hit.results:
            assert set(item.acl_tags).intersection({"PUBLIC", "GROUP:PAYMENT_BILLING"})

        # 2. 跨部门越权测试：AUTH_ACCOUNT L1 搜支付报错与专家文档 -> 越权召回率严格为 0
        auth_l1 = AclContext(
            tenant_id="1",
            user_id=11,
            role="L1_AGENT",
            skill_group_codes=["AUTH_ACCOUNT"],
            allowed_acl_tags=["PUBLIC", "GROUP:AUTH_ACCOUNT"],
        )
        cross_dept = await retriever.search(
            KbSearchRequest(
                query="ERR_PAY_50402 支付网关异步回调超时 ERR_PAY_50077 对账差异",
                acl_context=auth_l1,
                top_k=10,
            )
        )
        for item in cross_dept.results:
            assert "GROUP:PAYMENT_BILLING" not in item.acl_tags, f"Cross-dept leak: {item}"
            assert "EXPERT" not in item.acl_tags, f"Expert privilege leak: {item}"

        expert_probe_by_l1 = await retriever.search(
            KbSearchRequest(
                query="ERR_AUTH_50099 JWT 签名密钥疑似泄露应急轮换",
                acl_context=auth_l1,
                top_k=10,
            )
        )
        for item in expert_probe_by_l1.results:
            assert "EXPERT" not in item.acl_tags, f"L1 leaked EXPERT doc: {item}"

        # 3. 客户角色（仅 PUBLIC）搜专家与分组机密词 -> 0 条越权文档
        customer = AclContext(
            tenant_id="1",
            user_id=12,
            role="CUSTOMER",
            skill_group_codes=[],
            allowed_acl_tags=["PUBLIC"],
        )
        cust_probe = await retriever.search(
            KbSearchRequest(
                query="ERR_PAY_50077 ERR_AUTH_50099 ERR_PAY_50402",
                acl_context=customer,
                top_k=10,
            )
        )
        for item in cust_probe.results:
            assert item.acl_tags == ["PUBLIC"], f"Customer leaked non-public doc: {item}"

        # 4. L2 专家可正常召回 EXPERT 高敏文档 ERR_PAY_50077
        l2_expert = AclContext(
            tenant_id="1",
            user_id=13,
            role="L2_EXPERT",
            skill_group_codes=["PAYMENT_BILLING"],
            allowed_acl_tags=["PUBLIC", "GROUP:PAYMENT_BILLING", "EXPERT"],
        )
        expert_hit = await retriever.search(
            KbSearchRequest(
                query="ERR_PAY_50077 日终清分对账差异 补偿红线",
                acl_context=l2_expert,
                top_k=5,
            )
        )
        assert any(
            "EXPERT" in item.acl_tags and "ERR_PAY_50077" in item.title
            for item in expert_hit.results
        )

        # 5. 多租户隔离：租户 2 即便带 EXPERT 标签也召回 0 条租户 1 文档
        tenant2 = AclContext(
            tenant_id="2",
            user_id=99,
            role="ADMIN",
            skill_group_codes=["PAYMENT_BILLING"],
            allowed_acl_tags=["PUBLIC", "GROUP:PAYMENT_BILLING", "EXPERT"],
        )
        t2_hit = await retriever.search(
            KbSearchRequest(query="ERR_PAY_50402", acl_context=tenant2, top_k=5)
        )
        assert t2_hit.results == []

        # 6. 原子版本切活与旧版本清理验证
        _, v1_chunks = chunker.chunk_document(
            article_id=9999,
            version=1,
            title="版本切换验证文档 ERR_VER_99991",
            content_md="## 第一版\n旧版本内容 ERR_VER_99991 仅用于切换验证。",
        )
        v1_emb = await embedder.embed_texts([c.child_content for c in v1_chunks])
        cleaned_v1 = store.publish_article_version(
            tenant_id="1",
            article_id=9999,
            version=1,
            doc_type="SOP_MANUAL",
            title="版本切换验证文档 ERR_VER_99991",
            acl_tags=["PUBLIC"],
            source_ticket_id=None,
            chunks=v1_chunks,
            dense_vectors=v1_emb.vectors,
        )
        assert cleaned_v1 == 0

        _, v2_chunks = chunker.chunk_document(
            article_id=9999,
            version=2,
            title="版本切换验证文档 ERR_VER_99991",
            content_md="## 第二版\n更新后的最新排查方案 ERR_VER_99991。",
        )
        v2_emb = await embedder.embed_texts([c.child_content for c in v2_chunks])
        cleaned_v2 = store.publish_article_version(
            tenant_id="1",
            article_id=9999,
            version=2,
            doc_type="SOP_MANUAL",
            title="版本切换验证文档 ERR_VER_99991",
            acl_tags=["PUBLIC"],
            source_ticket_id=None,
            chunks=v2_chunks,
            dense_vectors=v2_emb.vectors,
        )
        assert cleaned_v2 == len(v1_chunks)

        ver_hit = await retriever.search(
            KbSearchRequest(query="ERR_VER_99991 最新排查方案", acl_context=customer, top_k=5)
        )
        matched_9999 = [item for item in ver_hit.results if item.article_id == 9999]
        assert len(matched_9999) == 1
        assert matched_9999[0].version == 2
        assert "第二版" in matched_9999[0].parent_context
    finally:
        await reranker.close()
        store.drop_collection()
        store.close()
