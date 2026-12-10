"""Request and response schemas for KB indexing, version switching, and ACL-RAG retrieval."""

from __future__ import annotations

from typing import Literal

from pydantic import Field

from ai_service.schemas.common import AclContext, AiMeta, CamelModel


class KbPublishRequest(CamelModel):
    """Request to index a new KB article version with parent-child chunks into Milvus."""

    tenant_id: str = Field(min_length=1)
    article_id: int
    version: int = Field(ge=1)
    doc_type: Literal["SOP_MANUAL", "RESOLVED_TICKET"]
    title: str = Field(min_length=1, max_length=200)
    content_md: str = Field(min_length=1)
    acl_tags: list[str] = Field(min_length=1)
    source_ticket_id: int | None = None


class KbPublishResponse(CamelModel):
    """Result summary after atomic Milvus version activation and stale chunk cleanup."""

    article_id: int
    version: int
    parent_count: int = Field(ge=0)
    child_chunk_count: int = Field(ge=0)
    cleaned_old_chunk_count: int = Field(ge=0)
    meta: AiMeta


class KbSearchRequest(CamelModel):
    """Internal ACL-enforced hybrid retrieval request for testing and agent orchestration."""

    query: str = Field(min_length=1)
    acl_context: AclContext
    top_k: int = Field(default=5, ge=1, le=20)
    doc_type: Literal["SOP_MANUAL", "RESOLVED_TICKET"] | None = None
    use_rerank: bool = True


class KbSearchResultItem(CamelModel):
    """Single retrieved evidence chunk enriched with parent context and citation refId."""

    ref_id: str
    chunk_id: str
    parent_id: str
    article_id: int
    source_ticket_id: int | None = None
    doc_type: str
    version: int
    title: str
    child_snippet: str
    parent_context: str
    score: float
    acl_tags: list[str] = Field(default_factory=list)


class KbSearchResponse(CamelModel):
    """ACL-filtered retrieval output with citation lookup map."""

    results: list[KbSearchResultItem] = Field(default_factory=list)
    applied_filter_expr: str
    reranked: bool
    latency_ms: int = Field(ge=0)


class KbArchiveRequest(CamelModel):
    """Request to purge all Milvus chunks for an archived KB article."""

    tenant_id: str = Field(min_length=1)
    article_id: int = Field(gt=0)


class KbArchiveResponse(CamelModel):
    """Confirmation of deleted chunk count for an archived KB article."""

    article_id: int
    deleted_chunk_count: int
