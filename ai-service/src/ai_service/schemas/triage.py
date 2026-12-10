"""Request and response schemas for POST /v1/ai/triage."""

from __future__ import annotations

from typing import Literal

from pydantic import Field

from ai_service.schemas.common import AiMeta, CamelModel


class TriageRequest(CamelModel):
    """Ticket creation payload submitted by Java MQ triage consumer."""

    tenant_id: str = Field(min_length=1)
    ticket_id: int
    ticket_no: str = Field(min_length=1)
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(min_length=1)
    error_log: str | None = None
    available_skill_groups: list[str] = Field(min_length=1)


class SimilarTicketItem(CamelModel):
    """Historical resolved ticket or SOP item recalled during triage."""

    article_id: int
    source_ticket_id: int | None = None
    title: str
    score: float
    snippet: str = ""


class TriageResponse(CamelModel):
    """Structured triage decision plus Top-3 similar tickets and token metadata."""

    priority: Literal["P0", "P1", "P2", "P3"]
    skill_group_code: str
    summary: str
    suspected_error_codes: list[str] = Field(default_factory=list)
    confidence: float = Field(ge=0.0, le=1.0)
    similar_tickets: list[SimilarTicketItem] = Field(default_factory=list, max_length=3)
    meta: AiMeta
