"""Pydantic v2 camelCase schemas for POST /v1/ai/evolve/sop."""

from __future__ import annotations

from typing import Literal

from pydantic import Field

from ai_service.schemas.common import AiMeta, CamelModel
from ai_service.schemas.diagnose import TicketMessageItem


class EvolveSopRequest(CamelModel):
    """Closed-ticket payload sent by Java TicketEvolveConsumer."""

    tenant_id: str = Field(min_length=1)
    ticket_id: int
    ticket_no: str
    skill_group_code: str = Field(min_length=1)
    title: str = Field(min_length=1)
    description: str = Field(min_length=1)
    error_log: str | None = None
    comments: list[TicketMessageItem] = Field(default_factory=list)


class StructuredSop(CamelModel):
    """Redacted, structured troubleshooting SOP ready for expert Diff review."""

    title: str
    symptom: str
    root_cause: str
    troubleshooting_steps: list[str] = Field(default_factory=list)
    resolution: str
    error_codes: list[str] = Field(default_factory=list)
    suggested_acl_tags: list[str] = Field(default_factory=list)
    pii_redacted_count: int = Field(default=0, ge=0)


class EvolveSopResponse(CamelModel):
    """4-step offline knowledge evolution decision and deduplication match."""

    worth_saving: bool
    gate_reason: str
    dedup_action: Literal["NEW", "UPDATE", "DUPLICATE", "SKIPPED"]
    matched_article_id: int | None = None
    similarity_score: float | None = None
    structured_sop: StructuredSop | None = None
    meta: AiMeta
