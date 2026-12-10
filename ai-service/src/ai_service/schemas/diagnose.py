"""Pydantic v2 camelCase schemas for POST /v1/ai/diagnose/stream and SSE events."""

from __future__ import annotations

from datetime import datetime
from typing import Any, Literal

from pydantic import Field

from ai_service.schemas.common import AclContext, AiMeta, CamelModel


class TicketMessageItem(CamelModel):
    """Single historical comment included in ticket diagnosis context."""

    author_role: str
    visibility: Literal["PUBLIC", "INTERNAL"]
    content: str
    create_time: datetime


class DiagnoseStreamRequest(CamelModel):
    """Streaming diagnosis request sent from Java SSE gateway with authoritative AclContext."""

    thread_id: str | None = None
    ticket_id: int
    ticket_no: str
    customer_id: int
    title: str
    description: str
    error_log: str | None = None
    priority: Literal["P0", "P1", "P2", "P3"]
    user_question: str | None = None
    recent_comments: list[TicketMessageItem] = Field(default_factory=list)
    acl_context: AclContext


class DiagnoseStepEvent(CamelModel):
    """SSE 'step' event reporting LangGraph node execution progress."""

    step: Literal["acl_rag", "mcp_tools", "synthesize", "hitl_check"]
    status: Literal["running", "completed", "skipped"]
    message: str
    latency_ms: int | None = None


class DiagnoseToolEvent(CamelModel):
    """SSE 'tool' event summarizing a read-only FastMCP tool call."""

    tool_name: str
    status: Literal["success", "failed"]
    summary: str
    latency_ms: int


class DiagnoseTokenEvent(CamelModel):
    """SSE 'token' incremental text chunk."""

    delta: str


class DiagnoseCitationEvent(CamelModel):
    """SSE 'citation' event mapping [S1] back to retrieved evidence and ACL tags."""

    ref_id: str
    article_id: int
    title: str
    snippet: str
    score: float
    acl_tags: list[str] = Field(default_factory=list)


class DiagnoseInterruptEvent(CamelModel):
    """SSE 'interrupt' event signaling LangGraph HITL suspension awaiting expert approval."""

    thread_id: str
    action_type: Literal["ESCALATE_P0", "COMPENSATION", "BATCH_CLOSE"]
    reason: str
    action_payload: dict[str, Any] = Field(default_factory=dict)


class DiagnoseDoneEvent(CamelModel):
    """SSE 'done' terminal summary with final draft and token usage metadata."""

    thread_id: str
    interrupted: bool
    reply_draft: str
    meta: AiMeta
