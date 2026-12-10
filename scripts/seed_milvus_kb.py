"""Seed all 40 ResolveFlow knowledge base documents into live Milvus 2.6 using real DashScope embeddings."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

from ai_service.clients.embedding import EmbeddingClient
from ai_service.core.config import Settings
from ai_service.rag.chunker import ParentChildChunker
from ai_service.rag.milvus_store import MilvusKbStore

SEED_DIR = Path(__file__).resolve().parents[1] / "ai-service" / "knowledge" / "seed"


async def main() -> None:
    settings = Settings()
    assert settings.has_real_dashscope_key, "DASHSCOPE_API_KEY must be configured in deploy/compose/.env"

    sops = json.loads((SEED_DIR / "sop_manuals.json").read_text(encoding="utf-8"))
    tickets = json.loads((SEED_DIR / "resolved_tickets.json").read_text(encoding="utf-8"))
    all_docs = sops + tickets

    store = MilvusKbStore(settings)
    assert store.ping(), "Milvus 2.6 must be running on 127.0.0.1:19530"
    store.ensure_collection()

    embedder = EmbeddingClient(settings)
    chunker = ParentChildChunker()
    total_chunks = 0
    total_tokens = 0

    try:
        for idx, doc in enumerate(all_docs, start=1):
            article_id = 1000 + idx
            _, chunks = chunker.chunk_document(
                article_id=article_id,
                version=1,
                title=doc["title"],
                content_md=doc["contentMd"],
            )
            emb = await embedder.embed_texts([c.child_content for c in chunks])
            total_tokens += emb.total_tokens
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
            total_chunks += len(chunks)
        print(
            f"Indexed {len(all_docs)} real docs ({total_chunks} parent-child chunks, "
            f"{total_tokens} tokens via {settings.embedding_model}) into Milvus collection '{settings.milvus_collection}'"
        )
    finally:
        await embedder.close()
        store.close()


if __name__ == "__main__":
    asyncio.run(main())
