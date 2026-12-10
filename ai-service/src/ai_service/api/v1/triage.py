"""Structured ticket triage endpoint (POST /v1/ai/triage) with Top-3 similar ticket recall."""

from __future__ import annotations

import logging

from fastapi import APIRouter, Depends

from ai_service.core.container import AppContainer, get_container
from ai_service.core.security import verify_internal_token
from ai_service.core.text_utils import extract_error_codes
from ai_service.core.tracing import get_current_trace_id
from ai_service.schemas.common import AclContext, AiMeta
from ai_service.schemas.kb import KbSearchRequest
from ai_service.schemas.triage import SimilarTicketItem, TriageRequest, TriageResponse

logger = logging.getLogger(__name__)

_VALID_PRIORITIES = {"P0", "P1", "P2", "P3"}

router = APIRouter(
    prefix="/v1/ai",
    tags=["AI-Triage"],
    dependencies=[Depends(verify_internal_token)],
)


def _build_triage_prompts(
    request: TriageRequest,
    similar_items: list[SimilarTicketItem],
) -> tuple[str, str]:
    groups = ", ".join(request.available_skill_groups)
    system_prompt = (
        "你是企业级技术支持工单分诊专家。请根据工单标题、描述、报错日志与相似历史工单，"
        "严格输出 JSON 对象，不得包含额外解释或 Markdown 代码块。\n"
        "JSON 必须包含以下字段：\n"
        '- "priority": 只能是 "P0" | "P1" | "P2" | "P3" 之一'
        "（P0 全站阻断/资金事故，P1 核心故障，P2 一般缺陷，P3 咨询）\n"
        f'- "skillGroupCode": 必须严格从 [{groups}] 中选择最匹配的一个\n'
        '- "summary": 不超过 120 字的中文核心问题摘要与初步排查方向\n'
        '- "suspectedErrorCodes": 字符串数组，列出关键报错码\n'
        '- "confidence": 0.0 到 1.0 之间的浮点数'
    )

    similar_lines = "\n".join(
        f"- [{idx}] {item.title} (score={item.score:.3f}): {item.snippet[:160]}"
        for idx, item in enumerate(similar_items, start=1)
    )
    if not similar_lines:
        similar_lines = "(暂无相似历史工单)"

    user_prompt = (
        f"工单号: {request.ticket_no}\n"
        f"标题: {request.title}\n"
        f"描述: {request.description}\n"
        f"报错日志: {request.error_log or '(无)'}\n"
        f"相似历史工单:\n{similar_lines}"
    )
    return system_prompt, user_prompt


@router.post("/triage", response_model=TriageResponse, response_model_by_alias=True)
async def triage_ticket(
    request: TriageRequest,
    container: AppContainer = Depends(get_container),
) -> TriageResponse:
    """Classify incoming ticket priority & skill group and recall Top-3 similar resolved tickets."""
    similar_tickets = await _recall_similar_tickets_fail_open(request, container)
    system_prompt, user_prompt = _build_triage_prompts(request, similar_tickets)

    llm_result = await container.llm_client.complete_json(
        scene="triage",
        model_name=container.settings.llm_triage_model,
        system_prompt=system_prompt,
        user_prompt=user_prompt,
        temperature=0.1,
    )
    raw = llm_result.data

    raw_priority = str(raw.get("priority", "P2")).upper().strip()
    priority = raw_priority if raw_priority in _VALID_PRIORITIES else "P2"

    # 强制把 LLM 输出技能组收敛到可用白名单内：防止模型幻觉出非法组编码导致 Java 路由失败。
    raw_group = str(raw.get("skillGroupCode", "")).strip()
    skill_group_code = (
        raw_group
        if raw_group in request.available_skill_groups
        else request.available_skill_groups[0]
    )

    regex_codes = extract_error_codes(request.title, request.description, request.error_log)
    llm_codes = [str(c).strip() for c in (raw.get("suspectedErrorCodes") or []) if str(c).strip()]
    merged_codes = list(dict.fromkeys([*regex_codes, *llm_codes]))

    raw_conf = raw.get("confidence", 0.75)
    try:
        confidence = max(0.0, min(1.0, float(raw_conf)))
    except (TypeError, ValueError):
        confidence = 0.75

    summary = str(raw.get("summary") or request.title).strip()[:300]

    return TriageResponse(
        priority=priority,  # type: ignore[arg-type]
        skill_group_code=skill_group_code,
        summary=summary,
        suspected_error_codes=merged_codes,
        confidence=round(confidence, 4),
        similar_tickets=similar_tickets,
        meta=AiMeta(
            model_name=llm_result.model_name,
            prompt_tokens=llm_result.prompt_tokens,
            completion_tokens=llm_result.completion_tokens,
            total_tokens=llm_result.total_tokens,
            latency_ms=llm_result.latency_ms,
            trace_id=get_current_trace_id(),
        ),
    )


async def _recall_similar_tickets_fail_open(
    request: TriageRequest,
    container: AppContainer,
) -> list[SimilarTicketItem]:
    query = f"{request.title}\n{request.error_log or ''}\n{request.description[:300]}".strip()
    acl_tags = ["PUBLIC", *[f"GROUP:{code}" for code in request.available_skill_groups]]
    acl_ctx = AclContext(
        tenant_id=request.tenant_id,
        user_id=0,
        role="L1_AGENT",
        skill_group_codes=request.available_skill_groups,
        allowed_acl_tags=acl_tags,
    )
    try:
        search_resp = await container.retriever.search(
            KbSearchRequest(
                query=query,
                acl_context=acl_ctx,
                top_k=3,
                doc_type="RESOLVED_TICKET",
                use_rerank=False,
            )
        )
        return [
            SimilarTicketItem(
                article_id=item.article_id,
                source_ticket_id=item.source_ticket_id,
                title=item.title,
                score=item.score,
                snippet=item.child_snippet[:240],
            )
            for item in search_resp.results[:3]
        ]
    except Exception as exc:  # noqa: BLE001
        # 相似历史工单召回为增强项，Milvus 暂不可用或空库时不阻断主分诊定级。
        logger.warning("Similar ticket recall skipped (fail-open): %s", exc)
        return []
