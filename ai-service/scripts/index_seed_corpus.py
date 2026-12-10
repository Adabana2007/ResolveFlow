"""CLI helper to index all 40 anonymized seed documents into Milvus 2.6 via DashScope embeddings."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

from ai_service.core.config import get_settings
from ai_service.core.container import build_container

SEED_DIR = Path(__file__).resolve().parents[1] / "knowledge" / "seed"


async def main(tenant_id: str = "1") -> None:
    settings = get_settings()
    container = build_container(settings)
    try:
        sops = json.loads((SEED_DIR / "sop_manuals.json").read_text(encoding="utf-8"))
        tickets = json.loads((SEED_DIR / "resolved_tickets.json").read_text(encoding="utf-8"))
        all_docs = sops + tickets
        total_chunks = 0

        for idx, doc in enumerate(all_docs, start=1):
            article_id = 1000 + idx
            _, chunks = container.chunker.chunk_document(
                article_id=article_id,
                version=1,
                title=doc["title"],
                content_md=doc["contentMd"],
            )
            embed = await container.embedding_client.embed_texts([c.child_content for c in chunks])
            container.milvus_store.publish_article_version(
                tenant_id=tenant_id,
                article_id=article_id,
                version=1,
                doc_type=doc["docType"],
                title=doc["title"],
                acl_tags=doc["aclTags"],
                source_ticket_id=article_id if doc["docType"] == "RESOLVED_TICKET" else None,
                chunks=chunks,
                dense_vectors=embed.vectors,
            )
            total_chunks += len(chunks)
            print(f"[INDEXED] {idx}/{len(all_docs)} {doc['seedId']} -> {len(chunks)} chunks")

        print(f"Done: indexed {len(all_docs)} documents ({total_chunks} child chunks) into Milvus.")
    finally:
        await container.close()


if __name__ == "__main__":
    asyncio.run(main())
