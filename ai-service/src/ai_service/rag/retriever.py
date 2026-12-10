"""ACL Pre-filter Hybrid RAG retriever combining Milvus RRF search and DashScope Rerank."""

from __future__ import annotations

import time

from ai_service.clients.embedding import EmbeddingClient
from ai_service.clients.rerank import RerankClient
from ai_service.rag.milvus_store import MilvusKbStore, RawHit, build_acl_filter_expr
from ai_service.schemas.kb import KbSearchRequest, KbSearchResponse, KbSearchResultItem


class AclHybridRetriever:
    """Executes fail-closed ACL Pre-filter -> Dense+BM25+RRF -> optional Rerank."""

    def __init__(
        self,
        *,
        store: MilvusKbStore,
        embedding_client: EmbeddingClient,
        rerank_client: RerankClient,
    ) -> None:
        self._store = store
        self._embedding_client = embedding_client
        self._rerank_client = rerank_client

    async def search(self, request: KbSearchRequest) -> KbSearchResponse:
        started = time.perf_counter()

        # 权限标签白名单为空时 fail-closed 返回空集：绝不允许跳过 ACL 过滤回退为全库检索。
        if not request.acl_context.allowed_acl_tags:
            return KbSearchResponse(
                results=[],
                applied_filter_expr="DENY_ALL_EMPTY_ACL",
                reranked=False,
                latency_ms=int((time.perf_counter() - started) * 1000),
            )

        filter_expr = build_acl_filter_expr(
            tenant_id=request.acl_context.tenant_id,
            allowed_acl_tags=request.acl_context.allowed_acl_tags,
            doc_type=request.doc_type,
        )
        embed_result = await self._embedding_client.embed_texts([request.query])
        query_vector = embed_result.vectors[0]

        recall_limit = max(request.top_k * 3, 12) if request.use_rerank else request.top_k
        candidates: list[RawHit] = self._store.hybrid_search(
            query_text=request.query,
            query_dense_vector=query_vector,
            filter_expr=filter_expr,
            limit=recall_limit,
        )

        reranked = False
        final_hits: list[tuple[RawHit, float]] = [(h, h.score) for h in candidates[: request.top_k]]

        if request.use_rerank and len(candidates) > 1:
            rerank_items = await self._rerank_client.rerank(
                query=request.query,
                documents=[h.parent_content for h in candidates],
                top_n=request.top_k,
            )
            if rerank_items is not None:
                reranked = True
                final_hits = [
                    (candidates[item.index], item.relevance_score)
                    for item in rerank_items
                    if 0 <= item.index < len(candidates)
                ]

        results = [
            KbSearchResultItem(
                ref_id=f"S{idx}",
                chunk_id=hit.chunk_id,
                parent_id=hit.parent_id,
                article_id=hit.article_id,
                source_ticket_id=hit.source_ticket_id,
                doc_type=hit.doc_type,
                version=hit.version,
                title=hit.title,
                child_snippet=hit.child_content,
                parent_context=hit.parent_content,
                score=round(score, 6),
                acl_tags=hit.acl_tags,
            )
            for idx, (hit, score) in enumerate(final_hits, start=1)
        ]

        latency_ms = int((time.perf_counter() - started) * 1000)
        return KbSearchResponse(
            results=results,
            applied_filter_expr=filter_expr,
            reranked=reranked,
            latency_ms=latency_ms,
        )
