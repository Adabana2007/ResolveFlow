"""KB indexing (POST /v1/ai/kb/publish) and ACL-enforced hybrid retrieval endpoints."""

from __future__ import annotations

from fastapi import APIRouter, Depends

from ai_service.core.container import AppContainer, get_container
from ai_service.core.security import verify_internal_token
from ai_service.core.tracing import get_current_trace_id
from ai_service.schemas.common import AiMeta
from ai_service.schemas.kb import (
    KbArchiveRequest,
    KbArchiveResponse,
    KbPublishRequest,
    KbPublishResponse,
    KbSearchRequest,
    KbSearchResponse,
)

router = APIRouter(
    prefix="/v1/ai/kb",
    tags=["AI-KB"],
    dependencies=[Depends(verify_internal_token)],
)


@router.post("/publish", response_model=KbPublishResponse, response_model_by_alias=True)
async def publish_kb_article(
    request: KbPublishRequest,
    container: AppContainer = Depends(get_container),
) -> KbPublishResponse:
    """Chunk article into parent-child slices, embed dense vectors, and publish to Milvus."""
    parent_count, chunks = container.chunker.chunk_document(
        article_id=request.article_id,
        version=request.version,
        title=request.title,
        content_md=request.content_md,
    )
    embed_result = await container.embedding_client.embed_texts(
        [chunk.child_content for chunk in chunks]
    )
    cleaned_old = container.milvus_store.publish_article_version(
        tenant_id=request.tenant_id,
        article_id=request.article_id,
        version=request.version,
        doc_type=request.doc_type,
        title=request.title,
        acl_tags=request.acl_tags,
        source_ticket_id=request.source_ticket_id,
        chunks=chunks,
        dense_vectors=embed_result.vectors,
    )

    return KbPublishResponse(
        article_id=request.article_id,
        version=request.version,
        parent_count=parent_count,
        child_chunk_count=len(chunks),
        cleaned_old_chunk_count=cleaned_old,
        meta=AiMeta(
            model_name=embed_result.model_name,
            prompt_tokens=embed_result.total_tokens,
            completion_tokens=0,
            total_tokens=embed_result.total_tokens,
            latency_ms=embed_result.latency_ms,
            trace_id=get_current_trace_id(),
        ),
    )


@router.post("/search", response_model=KbSearchResponse, response_model_by_alias=True)
async def search_kb(
    request: KbSearchRequest,
    container: AppContainer = Depends(get_container),
) -> KbSearchResponse:
    """Execute strict Pre-filter ACL + Hybrid (Dense+BM25+RRF) + optional Rerank retrieval."""
    return await container.retriever.search(request)


@router.post("/archive", response_model=KbArchiveResponse, response_model_by_alias=True)
async def archive_kb_article(
    request: KbArchiveRequest,
    container: AppContainer = Depends(get_container),
) -> KbArchiveResponse:
    """Purge all vector slices of an archived article from Milvus immediately."""
    deleted = container.milvus_store.delete_article_chunks(
        tenant_id=request.tenant_id,
        article_id=request.article_id,
    )
    return KbArchiveResponse(article_id=request.article_id, deleted_chunk_count=deleted)
