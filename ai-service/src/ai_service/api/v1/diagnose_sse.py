"""SSE streaming diagnosis endpoint (POST /v1/ai/diagnose/stream) with disconnect stop-loss."""

from __future__ import annotations

import asyncio
import json
import logging
import time
import uuid
from collections.abc import AsyncIterator
from typing import Any

from fastapi import APIRouter, Depends, Request
from fastapi.responses import StreamingResponse

from ai_service.agent.diagnose_graph import DiagnoseState
from ai_service.core.container import AppContainer, get_container
from ai_service.core.errors import build_error_payload
from ai_service.core.security import verify_internal_token
from ai_service.core.tracing import get_current_trace_id
from ai_service.schemas.common import AiMeta
from ai_service.schemas.diagnose import (
    DiagnoseCitationEvent,
    DiagnoseDoneEvent,
    DiagnoseInterruptEvent,
    DiagnoseStepEvent,
    DiagnoseStreamRequest,
    DiagnoseTokenEvent,
    DiagnoseToolEvent,
)

logger = logging.getLogger(__name__)

router = APIRouter(
    prefix="/v1/ai/diagnose",
    tags=["AI-Diagnose"],
    dependencies=[Depends(verify_internal_token)],
)


def _format_sse(event: str, data_obj: Any) -> str:
    payload = data_obj.model_dump(by_alias=True) if hasattr(data_obj, "model_dump") else data_obj
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.post("/stream")
async def diagnose_stream(
    body: DiagnoseStreamRequest,
    http_request: Request,
    container: AppContainer = Depends(get_container),
) -> StreamingResponse:
    """Stream step/tool/citation/token/interrupt/done SSE events; abort promptly on disconnect."""
    thread_id = body.thread_id or f"diag-{body.ticket_id}-{uuid.uuid4().hex[:12]}"
    trace_id = get_current_trace_id()
    started = time.perf_counter()

    initial_state: DiagnoseState = {
        "thread_id": thread_id,
        "ticket_id": body.ticket_id,
        "ticket_no": body.ticket_no,
        "customer_id": body.customer_id,
        "title": body.title,
        "description": body.description,
        "error_log": body.error_log,
        "priority": body.priority,
        "user_question": body.user_question,
        "acl_context_dict": body.acl_context.model_dump(by_alias=True),
    }

    async def event_generator() -> AsyncIterator[str]:
        interrupted = False
        reply_draft = ""
        model_name = container.settings.llm_diagnose_model
        prompt_tokens = 0
        completion_tokens = 0
        total_tokens = 0

        try:
            yield _format_sse(
                "step",
                DiagnoseStepEvent(
                    step="acl_rag",
                    status="running",
                    message="正在并行执行 ACL-RAG 知识检索与 MCP 业务查询...",
                ),
            )

            async for update in container.diagnose_workflow.stream_updates(
                initial_state, thread_id
            ):
                # 实时检测上游连接断开：Java SseEmitter 取消订阅后立即终止生成止损。
                if await http_request.is_disconnected():
                    logger.info(
                        "Client disconnected during diagnose stream, aborting threadId=%s",
                        thread_id,
                    )
                    return

                if "acl_rag" in update:
                    rag_data = update["acl_rag"]
                    citations = rag_data.get("rag_citations") or []
                    yield _format_sse(
                        "step",
                        DiagnoseStepEvent(
                            step="acl_rag",
                            status="completed",
                            message=f"ACL-RAG 召回 {len(citations)} 条合规知识依据",
                            latency_ms=rag_data.get("rag_latency_ms"),
                        ),
                    )
                    for cit in citations:
                        yield _format_sse(
                            "citation",
                            DiagnoseCitationEvent(
                                ref_id=cit["refId"],
                                article_id=cit["articleId"],
                                title=cit["title"],
                                snippet=cit.get("childSnippet", "")[:240],
                                score=float(cit.get("score", 0.0)),
                                acl_tags=list(cit.get("aclTags") or []),
                            ),
                        )

                if "mcp_tools" in update:
                    mcp_data = update["mcp_tools"]
                    for tool_evt in mcp_data.get("mcp_tool_events") or []:
                        yield _format_sse("tool", DiagnoseToolEvent.model_validate(tool_evt))
                    yield _format_sse(
                        "step",
                        DiagnoseStepEvent(
                            step="mcp_tools",
                            status="completed",
                            message="FastMCP 只读业务上下文查询完成",
                            latency_ms=mcp_data.get("mcp_latency_ms"),
                        ),
                    )

                if "synthesize" in update:
                    synth = update["synthesize"]
                    model_name = str(synth.get("model_name") or model_name)
                    prompt_tokens = int(synth.get("prompt_tokens") or 0)
                    completion_tokens = int(synth.get("completion_tokens") or 0)
                    total_tokens = int(synth.get("total_tokens") or 0)
                    reply_draft = str(synth.get("reply_draft") or "")
                    diagnosis_text = str(synth.get("diagnosis_text") or "")

                    yield _format_sse(
                        "step",
                        DiagnoseStepEvent(
                            step="synthesize",
                            status="completed",
                            message="诊断结论生成完成",
                            latency_ms=synth.get("synth_latency_ms"),
                        ),
                    )

                    # 分片流式吐出诊断文本，每次切片均检查断连状态支持客户端秒级止损。
                    chunk_size = 24
                    for idx in range(0, len(diagnosis_text), chunk_size):
                        if await http_request.is_disconnected():
                            logger.info(
                                "Client disconnected mid-token stream threadId=%s", thread_id
                            )
                            return
                        yield _format_sse(
                            "token",
                            DiagnoseTokenEvent(delta=diagnosis_text[idx : idx + chunk_size]),
                        )
                        await asyncio.sleep(0)

                if "__interrupt__" in update:
                    interrupts = update["__interrupt__"]
                    if interrupts:
                        raw_val = getattr(interrupts[0], "value", interrupts[0])
                        if isinstance(raw_val, dict):
                            interrupted = True
                            yield _format_sse(
                                "interrupt",
                                DiagnoseInterruptEvent(
                                    thread_id=thread_id,
                                    action_type=raw_val["actionType"],
                                    reason=str(raw_val.get("reason", "触发高危动作人工审批")),
                                    action_payload=dict(raw_val.get("actionPayload") or {}),
                                ),
                            )

            total_latency = int((time.perf_counter() - started) * 1000)
            yield _format_sse(
                "done",
                DiagnoseDoneEvent(
                    thread_id=thread_id,
                    interrupted=interrupted,
                    reply_draft=reply_draft,
                    meta=AiMeta(
                        model_name=model_name,
                        prompt_tokens=prompt_tokens,
                        completion_tokens=completion_tokens,
                        total_tokens=total_tokens,
                        latency_ms=total_latency,
                        trace_id=trace_id,
                    ),
                ),
            )
        except asyncio.CancelledError:
            logger.info(
                "Diagnose SSE task cancelled by upstream disconnect: threadId=%s", thread_id
            )
            raise
        except Exception as exc:  # noqa: BLE001
            logger.exception("Diagnose SSE stream failed: threadId=%s", thread_id)
            yield _format_sse(
                "error",
                build_error_payload(
                    error_code="AI_DIAGNOSE_STREAM_ERROR",
                    error_message=str(exc),
                    user_message="AI 诊断流式生成异常，请稍后重试",
                    retryable=True,
                ),
            )

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
            "X-Trace-Id": trace_id,
        },
    )
