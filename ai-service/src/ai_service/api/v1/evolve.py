"""Post-closure SOP self-evolution endpoint (POST /v1/ai/evolve/sop)."""

from __future__ import annotations

from fastapi import APIRouter, Depends

from ai_service.core.container import AppContainer, get_container
from ai_service.core.security import verify_internal_token
from ai_service.core.tracing import get_current_trace_id
from ai_service.schemas.common import AiMeta
from ai_service.schemas.evolve import EvolveSopRequest, EvolveSopResponse, StructuredSop

router = APIRouter(
    prefix="/v1/ai/evolve",
    tags=["AI-Evolve"],
    dependencies=[Depends(verify_internal_token)],
)


@router.post("/sop", response_model=EvolveSopResponse, response_model_by_alias=True)
async def evolve_sop(
    request: EvolveSopRequest,
    container: AppContainer = Depends(get_container),
) -> EvolveSopResponse:
    """Run 4-step offline pipeline: value gate -> PII redaction -> SOP extraction -> dedup."""
    result = await container.evolve_workflow.run(request)
    raw_sop = result.get("structured_sop")
    sop = StructuredSop.model_validate(raw_sop) if isinstance(raw_sop, dict) else None

    return EvolveSopResponse(
        worth_saving=bool(result.get("worth_saving", False)),
        gate_reason=str(result.get("gate_reason") or ""),
        dedup_action=result.get("dedup_action", "SKIPPED"),
        matched_article_id=result.get("matched_article_id"),
        similarity_score=result.get("similarity_score"),
        structured_sop=sop,
        meta=AiMeta(
            model_name=str(result.get("model_name") or container.settings.llm_evolve_model),
            prompt_tokens=int(result.get("prompt_tokens") or 0),
            completion_tokens=int(result.get("completion_tokens") or 0),
            total_tokens=int(result.get("total_tokens") or 0),
            latency_ms=int(result.get("total_latency_ms") or 0),
            trace_id=get_current_trace_id(),
        ),
    )
