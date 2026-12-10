"""Pydantic v2 camelCase schemas for POST /v1/ai/approvals/{threadId}/resume."""

from __future__ import annotations

from typing import Literal

from ai_service.schemas.common import AclContext, AiMeta, CamelModel


class ApprovalResumeRequest(CamelModel):
    """Callback payload invoked by Java AfterCommit once an L2 expert decides an approval."""

    approval_ticket_id: int
    decision: Literal["APPROVED", "REJECTED"]
    approver_id: int
    decision_comment: str | None = None
    acl_context: AclContext


class ApprovalResumeResponse(CamelModel):
    """Completed workflow output produced after LangGraph Command(resume=...)."""

    thread_id: str
    status: Literal["COMPLETED", "REJECTED_HANDLED"]
    final_diagnosis: str
    reply_draft: str
    meta: AiMeta
