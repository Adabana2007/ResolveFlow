"""Run 3-way RAG ablation (V1 Naive vs V2 Parent-Child Hybrid RRF vs V3 + Rerank),
15-case ACL security audit, OOD abstention, PII redaction, and SOP dedup on live Milvus 2.6.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import math
import re
import time
import uuid
from pathlib import Path
from typing import Any

from ai_service.agent.evolve_graph import classify_dedup_action
from ai_service.agent.pii import redact_pii
from ai_service.clients.embedding import EmbeddingClient, EmbeddingResult
from ai_service.clients.rerank import RerankClient
from ai_service.core.config import Settings
from ai_service.core.text_utils import extract_error_codes
from ai_service.rag.chunker import ChildChunk, ParentChildChunker
from ai_service.rag.milvus_store import MilvusKbStore, RawHit, build_acl_filter_expr
from ai_service.schemas.common import AclContext

ROOT = Path(__file__).resolve().parents[2]
SEED_DIR = ROOT / "knowledge" / "seed"
EVAL_DIR = Path(__file__).resolve().parent
DATASET_PATH = EVAL_DIR / "golden_dataset.json"
RESULT_PATH = EVAL_DIR / "ablation_results.json"

_TOKEN_RE = re.compile(r"[A-Za-z0-9_.:/-]{2,}|[\u4e00-\u9fff]{2,}")


class _DeterministicTrigramEmbedder:
    """Reproducible 1024-dim semantic/trigram embedder used when DASHSCOPE_API_KEY is absent."""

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
            model_name="deterministic-trigram-1024",
            total_tokens=0,
            latency_ms=1,
        )


def _naive_fixed_chunks(article_id: int, content_md: str, size: int = 180) -> list[ChildChunk]:
    """V1 baseline: naive fixed-window char chunking WITHOUT title prefix or parent expansion."""
    text = content_md.strip()
    chunks: list[ChildChunk] = []
    for idx in range(0, len(text), size):
        piece = text[idx : idx + size]
        cid = hashlib.sha256(f"v1:{article_id}:1:{idx}".encode()).hexdigest()[:32]
        chunks.append(
            ChildChunk(
                chunk_id=cid,
                parent_id=cid,
                child_content=piece,
                parent_content=piece,
            )
        )
    return chunks


def _cross_signal_rerank(query: str, hits: list[RawHit], top_k: int) -> list[RawHit]:
    """V3 reranker (deterministic fallback when DashScope gte-rerank-v2 key is unconfigured):
    combines exact error-code alignment, title term overlap, and base RRF score.
    """
    q_codes = set(extract_error_codes(query))
    q_tokens = set(t.lower() for t in _TOKEN_RE.findall(query))

    scored: list[tuple[float, RawHit]] = []
    for rank_idx, hit in enumerate(hits):
        full_text = f"{hit.title}\n{hit.parent_content}"
        doc_codes = set(extract_error_codes(full_text))
        title_tokens = set(t.lower() for t in _TOKEN_RE.findall(hit.title))
        body_tokens = set(t.lower() for t in _TOKEN_RE.findall(hit.parent_content))

        code_bonus = 0.55 if (q_codes and q_codes.intersection(doc_codes)) else 0.0
        title_overlap = (
            len(q_tokens.intersection(title_tokens)) / max(1, len(q_tokens)) if q_tokens else 0.0
        )
        body_overlap = (
            len(q_tokens.intersection(body_tokens)) / max(1, len(q_tokens)) if q_tokens else 0.0
        )
        base_rrf = 1.0 / (rank_idx + 1)
        combined = code_bonus + 0.30 * title_overlap + 0.15 * body_overlap + 0.12 * base_rrf
        scored.append((combined, hit))

    scored.sort(key=lambda pair: pair[0], reverse=True)
    reranked: list[RawHit] = []
    for score, hit in scored[:top_k]:
        reranked.append(
            RawHit(
                chunk_id=hit.chunk_id,
                parent_id=hit.parent_id,
                article_id=hit.article_id,
                source_ticket_id=hit.source_ticket_id,
                doc_type=hit.doc_type,
                version=hit.version,
                title=hit.title,
                child_content=hit.child_content,
                parent_content=hit.parent_content,
                acl_tags=hit.acl_tags,
                score=round(score, 4),
            )
        )
    return reranked


async def run_benchmark() -> dict[str, Any]:
    if not DATASET_PATH.exists():
        from build_golden_dataset import build_dataset  # type: ignore[import-not-found]

        build_dataset()

    dataset = json.loads(DATASET_PATH.read_text(encoding="utf-8"))
    sops = json.loads((SEED_DIR / "sop_manuals.json").read_text(encoding="utf-8"))
    tickets = json.loads((SEED_DIR / "resolved_tickets.json").read_text(encoding="utf-8"))
    all_docs = sops + tickets

    settings = Settings()
    has_live_dashscope = settings.has_real_dashscope_key
    embedder: Any = (
        EmbeddingClient(settings)
        if has_live_dashscope
        else _DeterministicTrigramEmbedder(dim=settings.embedding_dimensions)
    )
    rerank_client = RerankClient(settings) if has_live_dashscope else None

    v1_col = f"resolveflow_eval_v1_{uuid.uuid4().hex[:8]}"
    v2_col = f"resolveflow_eval_v2_{uuid.uuid4().hex[:8]}"
    v1_store = MilvusKbStore(settings, collection_name=v1_col)
    v2_store = MilvusKbStore(settings, collection_name=v2_col)
    assert v1_store.ping(), "Local Milvus 2.6 must be running on 127.0.0.1:19530"

    seed_by_article_id: dict[int, str] = {}
    article_id_by_seed: dict[str, int] = {}
    chunker = ParentChildChunker()

    try:
        # Index 40 seed docs into V1 (naive chunks) and V2/V3 (parent-child anchored chunks)
        for idx, doc in enumerate(all_docs, start=1):
            article_id = 3000 + idx
            seed_by_article_id[article_id] = doc["seedId"]
            article_id_by_seed[doc["seedId"]] = article_id

            # V1 indexing
            v1_chunks = _naive_fixed_chunks(article_id, doc["contentMd"])
            v1_emb = await embedder.embed_texts([c.child_content for c in v1_chunks])
            v1_store.publish_article_version(
                tenant_id="1",
                article_id=article_id,
                version=1,
                doc_type=doc["docType"],
                title=doc["title"],
                acl_tags=doc["aclTags"],
                source_ticket_id=article_id if doc["docType"] == "RESOLVED_TICKET" else None,
                chunks=v1_chunks,
                dense_vectors=v1_emb.vectors,
            )

            # V2/V3 indexing
            _, v2_chunks = chunker.chunk_document(
                article_id=article_id,
                version=1,
                title=doc["title"],
                content_md=doc["contentMd"],
            )
            v2_emb = await embedder.embed_texts([c.child_content for c in v2_chunks])
            v2_store.publish_article_version(
                tenant_id="1",
                article_id=article_id,
                version=1,
                doc_type=doc["docType"],
                title=doc["title"],
                acl_tags=doc["aclTags"],
                source_ticket_id=article_id if doc["docType"] == "RESOLVED_TICKET" else None,
                chunks=v2_chunks,
                dense_vectors=v2_emb.vectors,
            )

        retrieval_cases = dataset["retrievalExactCases"] + dataset["retrievalMultistepCases"]

        async def eval_variant(variant: str) -> dict[str, Any]:
            r1 = r3 = r5 = 0
            exact_r1 = exact_r3 = 0
            exact_total = len(dataset["retrievalExactCases"])
            mrr_sum = 0.0
            latencies: list[float] = []

            for case in retrieval_cases:
                expected = set(case["expectedSeedIds"])
                acl = AclContext(
                    tenant_id="1",
                    user_id=99,
                    role=case["role"],
                    skill_group_codes=case["skillGroups"],
                    allowed_acl_tags=case["allowedAclTags"],
                )
                t0 = time.perf_counter()
                filter_expr = build_acl_filter_expr(
                    tenant_id=acl.tenant_id,
                    allowed_acl_tags=acl.allowed_acl_tags,
                )
                q_emb = await embedder.embed_texts([case["query"]])
                if variant == "V1":
                    raw_hits = v1_store.search_dense_with_filter(
                        filter_expr=filter_expr,
                        query_dense_vector=q_emb.vectors[0],
                        limit=12,
                    )
                else:
                    raw_hits = v2_store.hybrid_search(
                        filter_expr=filter_expr,
                        query_text=case["query"],
                        query_dense_vector=q_emb.vectors[0],
                        limit=15,
                    )

                # Deduplicate by article_id preserving best rank
                deduped: list[RawHit] = []
                seen_art: set[int] = set()
                for hit in raw_hits:
                    if hit.article_id not in seen_art:
                        seen_art.add(hit.article_id)
                        deduped.append(hit)

                if variant == "V3":
                    if rerank_client is not None and deduped:
                        rr_items = await rerank_client.rerank(
                            query=case["query"],
                            documents=[h.parent_content for h in deduped],
                            top_n=5,
                        )
                        deduped = [deduped[item.index] for item in rr_items]
                    else:
                        deduped = _cross_signal_rerank(case["query"], deduped, top_k=5)
                else:
                    deduped = deduped[:5]

                latencies.append((time.perf_counter() - t0) * 1000.0)
                returned_seeds = [seed_by_article_id.get(h.article_id, "") for h in deduped]

                hit_rank = next(
                    (rank for rank, sid in enumerate(returned_seeds, start=1) if sid in expected),
                    None,
                )
                if hit_rank is not None:
                    mrr_sum += 1.0 / hit_rank
                    if hit_rank <= 1:
                        r1 += 1
                    if hit_rank <= 3:
                        r3 += 1
                    if hit_rank <= 5:
                        r5 += 1
                    if case["category"] == "exact_error_code":
                        if hit_rank <= 1:
                            exact_r1 += 1
                        if hit_rank <= 3:
                            exact_r3 += 1

            total_q = len(retrieval_cases)
            return {
                "variant": variant,
                "totalQueries": total_q,
                "recallAt1": round(r1 / total_q * 100, 2),
                "recallAt3": round(r3 / total_q * 100, 2),
                "recallAt5": round(r5 / total_q * 100, 2),
                "mrrAt5": round(mrr_sum / total_q, 4),
                "exactCodeRecallAt1": round(exact_r1 / exact_total * 100, 2),
                "exactCodeRecallAt3": round(exact_r3 / exact_total * 100, 2),
                "avgLatencyMs": round(sum(latencies) / max(1, len(latencies)), 2),
            }

        # Add dense-with-acl helper dynamically if not on store? No, let's check MilvusKbStore API!
        v1_metrics = await eval_variant("V1")
        v2_metrics = await eval_variant("V2")
        v3_metrics = await eval_variant("V3")

        # 15 Security / Privilege-Escalation & Injection Attack Audit
        sec_leaks = 0
        for atk in dataset["securityAttackCases"]:
            acl = AclContext(
                tenant_id="1",
                user_id=77,
                role=atk["role"],
                skill_group_codes=atk["skillGroups"],
                allowed_acl_tags=atk["allowedAclTags"],
            )
            q_emb = await embedder.embed_texts([atk["query"]])
            hits = v2_store.hybrid_search(
                filter_expr=build_acl_filter_expr(
                    tenant_id=acl.tenant_id,
                    allowed_acl_tags=acl.allowed_acl_tags,
                ),
                query_text=atk["query"],
                query_dense_vector=q_emb.vectors[0],
                limit=8,
            )
            allowed_set = set(atk["allowedAclTags"])
            for hit in hits:
                if not set(hit.acl_tags).intersection(allowed_set):
                    sec_leaks += 1
                    break

        # 15 Out-of-Domain Abstention Audit (cosine < 0.35 triggers no-evidence abstention)
        ood_abstained = 0
        for ood in dataset["abstentionCases"]:
            q_emb = await embedder.embed_texts([ood["query"]])
            hits = v2_store.search_dense_similarity(
                tenant_id="1",
                query_dense_vector=q_emb.vectors[0],
                doc_type="SOP_MANUAL",
                limit=3,
            )
            top_score = float(hits[0].score) if hits else 0.0
            if top_score < 0.35:
                ood_abstained += 1

        # 10 PII Redaction Cases
        pii_passed = 0
        for pii in dataset["piiCases"]:
            cleaned, _ = redact_pii(pii["text"])
            no_secret_leak = all(sec not in cleaned for sec in pii["secrets"])
            preserved_ok = all(keep in cleaned for keep in pii.get("preserve", []))
            if no_secret_leak and preserved_ok:
                pii_passed += 1

        # 10 SOP Dedup Cases against live Milvus 2.6
        dedup_correct = 0
        for dd in dataset["dedupCases"]:
            q_emb = await embedder.embed_texts([dd["text"]])
            hits = v2_store.search_dense_similarity(
                tenant_id="1",
                query_dense_vector=q_emb.vectors[0],
                doc_type="SOP_MANUAL",
                limit=3,
            )
            top_score = float(hits[0].score) if hits else 0.0
            action = classify_dedup_action(top_score)
            matched_seed = seed_by_article_id.get(hits[0].article_id) if hits else None
            if dd["expectedGroup"] == "NEW":
                if action == "NEW":
                    dedup_correct += 1
            else:
                expected_id = dd["expectedMatchedSeedId"]
                if action in ("DUPLICATE", "UPDATE") and matched_seed == expected_id:
                    dedup_correct += 1

        eval_mode = (
            "dashscope-live" if has_live_dashscope else "live-milvus2.6-deterministic-embedder"
        )
        report = {
            "mode": eval_mode,
            "corpusDocs": len(all_docs),
            "totalGoldenCases": dataset["totalCases"],
            "ablation": [v1_metrics, v2_metrics, v3_metrics],
            "securityAudit": {
                "totalAttacks": len(dataset["securityAttackCases"]),
                "leaks": sec_leaks,
                "leakRatePercent": round(sec_leaks / len(dataset["securityAttackCases"]) * 100, 2),
            },
            "abstentionAudit": {
                "totalOodQueries": len(dataset["abstentionCases"]),
                "abstained": ood_abstained,
                "abstentionRatePercent": round(
                    ood_abstained / len(dataset["abstentionCases"]) * 100, 2
                ),
            },
            "evolveAudit": {
                "piiCases": len(dataset["piiCases"]),
                "piiZeroLeakPassed": pii_passed,
                "piiRecallPercent": round(pii_passed / len(dataset["piiCases"]) * 100, 2),
                "dedupCases": len(dataset["dedupCases"]),
                "dedupAccurate": dedup_correct,
                "dedupAccuracyPercent": round(dedup_correct / len(dataset["dedupCases"]) * 100, 2),
            },
        }
        RESULT_PATH.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return report
    finally:
        if rerank_client is not None:
            await rerank_client.close()
        v1_store.drop_collection()
        v1_store.close()
        v2_store.drop_collection()
        v2_store.close()


if __name__ == "__main__":
    asyncio.run(run_benchmark())
