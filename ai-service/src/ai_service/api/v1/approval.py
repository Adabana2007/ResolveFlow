"""HITL approval resume endpoint (POST /v1/ai/approvals/{threadId}/resume)."""

from __future__ import annotations

import time

from fastapi import APIRouter, Depends

from ai_service.core.container import AppContainer, get_container
from ai_service.core.errors import AiServiceError
from ai_service.core.security import verify_internal_token
from ai_service.core.tracing import get_current_trace_id
from ai_service.schemas.approval import ApprovalResumeRequest, ApprovalResumeResponse
from ai_service.schemas.common import AiMeta

router = APIRouter(
    prefix="/v1/ai/approvals",
    tags=["AI-Diagnose"],
    dependencies=[Depends(verify_internal_token)],
)


@router.post(
    "/{thread_id}/resume",
    response_model=ApprovalResumeResponse,
    response_model_by_alias=True,
)
async def resume_approval_workflow(
    thread_id: str,
    body: ApprovalResumeRequest,
    container: AppContainer = Depends(get_container),
) -> ApprovalResumeResponse:
    """Resume a LangGraph thread suspended by interrupt() using Command(resume=...)."""
    started = time.perf_counter()
    try:
        result = await container.diagnose_workflow.resume_approval(
            thread_id=thread_id,
            decision=body.decision,
            approver_id=body.approver_id,
            decision_comment=body.decision_comment,
        )
    except LookupError as exc:
        raise AiServiceError(
            status_code=404,
            error_code="AI_THREAD_NOT_FOUND",
            error_message=str(exc),
            user_message="未找到挂起中的诊断审批会话，可能已处理或过期",
            retryable=False,
        ) from exc

    latency_ms = int((time.perf_counter() - started) * 1000)
    status = str(result.get("final_status") or "COMPLETED")
    return ApprovalResumeResponse(
        thread_id=thread_id,
        status=status,  # type: ignore[arg-type]
        final_diagnosis=str(result.get("final_diagnosis") or ""),
        reply_draft=str(result.get("final_reply_draft") or ""),
        meta=AiMeta(
            model_name=str(result.get("model_name") or container.settings.llm_diagnose_model),
            prompt_tokens=0,
            completion_tokens=0,
            total_tokens=0,
            latency_ms=latency_ms,
            trace_id=get_current_trace_id(),
        ),
    )
