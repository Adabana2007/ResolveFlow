"""4-step offline LangGraph pipeline: value gate -> PII redaction -> SOP extraction -> dedup."""

from __future__ import annotations

import logging
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any, Literal, TypedDict

from langgraph.graph import END, START, StateGraph

from ai_service.agent.pii import redact_pii
from ai_service.clients.embedding import EmbeddingClient
from ai_service.clients.llm import LlmClient
from ai_service.core.config import Settings
from ai_service.core.text_utils import extract_error_codes
from ai_service.rag.milvus_store import MilvusKbStore
from ai_service.schemas.evolve import EvolveSopRequest, StructuredSop

logger = logging.getLogger(__name__)

_LOW_VALUE_HINTS = (
    "重启好了",
    "已重启解决",
    "误报",
    "测试工单",
    "点错了",
    "自行恢复",
    "无需处理",
)
_DEDUP_UPDATE_THRESHOLD = 0.78
_DEDUP_DUPLICATE_THRESHOLD = 0.92


class EvolveState(TypedDict, total=False):
    """State passed through the 4-stage post-closure knowledge evolution graph."""

    request: dict[str, Any]
    worth_saving: bool
    gate_reason: str

    redacted_title: str
    redacted_description: str
    redacted_error_log: str
    redacted_comments: list[str]
    pii_redacted_count: int

    structured_sop: dict[str, Any] | None
    model_name: str
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int
    extract_latency_ms: int

    dedup_action: Literal["NEW", "UPDATE", "DUPLICATE", "SKIPPED"]
    matched_article_id: int | None
    similarity_score: float | None


@dataclass(frozen=True)
class SopExtractionResult:
    """Extracted structured SOP plus token accounting from LLM or test extractor."""

    sop: StructuredSop
    model_name: str
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int
    latency_ms: int


SopExtractorFn = Callable[[EvolveState], Awaitable[SopExtractionResult]]


def classify_dedup_action(similarity_score: float) -> Literal["NEW", "UPDATE", "DUPLICATE"]:
    """Classify similarity against existing KB articles per locked thresholds (0.78 / 0.92)."""
    if similarity_score > _DEDUP_DUPLICATE_THRESHOLD:
        return "DUPLICATE"
    if similarity_score >= _DEDUP_UPDATE_THRESHOLD:
        return "UPDATE"
    return "NEW"


class EvolveWorkflow:
    """Runs value gate -> PII redaction -> SOP extraction -> Milvus cosine deduplication."""

    def __init__(
        self,
        *,
        settings: Settings,
        llm_client: LlmClient,
        embedding_client: EmbeddingClient,
        milvus_store: MilvusKbStore,
        extractor: SopExtractorFn | None = None,
    ) -> None:
        self._settings = settings
        self._llm_client = llm_client
        self._embedding_client = embedding_client
        self._milvus_store = milvus_store
        self._extractor = extractor or self._default_llm_extract
        self._graph = self._build_graph().compile()

    def _build_graph(self) -> StateGraph:
        builder: StateGraph = StateGraph(EvolveState)
        builder.add_node("value_gate", self._value_gate_node)
        builder.add_node("pii_redact", self._pii_redact_node)
        builder.add_node("extract_sop", self._extract_sop_node)
        builder.add_node("dedup_search", self._dedup_search_node)

        builder.add_edge(START, "value_gate")
        builder.add_conditional_edges(
            "value_gate",
            lambda state: "pii_redact" if state.get("worth_saving") else END,
            {"pii_redact": "pii_redact", END: END},
        )
        builder.add_edge("pii_redact", "extract_sop")
        builder.add_edge("extract_sop", "dedup_search")
        builder.add_edge("dedup_search", END)
        return builder

    async def _value_gate_node(self, state: EvolveState) -> dict[str, Any]:
        req = state["request"]
        title = str(req.get("title") or "").strip()
        desc = str(req.get("description") or "").strip()
        comments = req.get("comments") or []
        comment_text = " ".join(str(c.get("content") or "") for c in comments).strip()
        combined = f"{title} {desc} {comment_text}".strip()

        # 过滤无复用价值的噪音单：避免“重启好了/误报”等碎片信息污染知识库召回质量。
        if not comments or len(comment_text) < 15 or len(combined) < 40:
            return {
                "worth_saving": False,
                "gate_reason": "工单排查与解决记录过短，缺少可复用的根因与排障步骤",
                "dedup_action": "SKIPPED",
                "model_name": "value-gate",
                "prompt_tokens": 0,
                "completion_tokens": 0,
                "total_tokens": 0,
                "extract_latency_ms": 0,
            }
        if any(hint in combined for hint in _LOW_VALUE_HINTS) and len(comment_text) < 60:
            return {
                "worth_saving": False,
                "gate_reason": "命中低价值噪音工单特征（如临时重启/误报），不入库沉淀",
                "dedup_action": "SKIPPED",
                "model_name": "value-gate",
                "prompt_tokens": 0,
                "completion_tokens": 0,
                "total_tokens": 0,
                "extract_latency_ms": 0,
            }

        return {
            "worth_saving": True,
            "gate_reason": "包含完整故障上下文与排查结论，准予进入脱敏与 SOP 提炼",
        }

    async def _pii_redact_node(self, state: EvolveState) -> dict[str, Any]:
        req = state["request"]
        r_title, c1 = redact_pii(str(req.get("title") or ""))
        r_desc, c2 = redact_pii(str(req.get("description") or ""))
        r_err, c3 = redact_pii(str(req.get("errorLog") or ""))

        total_hits = c1 + c2 + c3
        redacted_comments: list[str] = []
        for item in req.get("comments") or []:
            role = item.get("authorRole", "USER")
            vis = item.get("visibility", "PUBLIC")
            r_text, cnt = redact_pii(str(item.get("content") or ""))
            total_hits += cnt
            redacted_comments.append(f"[{role}/{vis}] {r_text}")

        return {
            "redacted_title": r_title,
            "redacted_description": r_desc,
            "redacted_error_log": r_err,
            "redacted_comments": redacted_comments,
            "pii_redacted_count": total_hits,
        }

    async def _extract_sop_node(self, state: EvolveState) -> dict[str, Any]:
        extracted = await self._extractor(state)
        sop = extracted.sop

        # 二次脱敏兜底：确保模型生成文本中绝不残留任何原始 PII 才允许落入草稿表和向量库。
        clean_title, e1 = redact_pii(sop.title)
        clean_symptom, e2 = redact_pii(sop.symptom)
        clean_root, e3 = redact_pii(sop.root_cause)
        clean_res, e4 = redact_pii(sop.resolution)
        extra_hits = e1 + e2 + e3 + e4
        clean_steps: list[str] = []
        for step in sop.troubleshooting_steps:
            c_step, cnt = redact_pii(step)
            extra_hits += cnt
            clean_steps.append(c_step)

        total_redacted = int(state.get("pii_redacted_count") or 0) + extra_hits
        final_sop = StructuredSop(
            title=clean_title,
            symptom=clean_symptom,
            root_cause=clean_root,
            troubleshooting_steps=clean_steps,
            resolution=clean_res,
            error_codes=sop.error_codes,
            suggested_acl_tags=sop.suggested_acl_tags
            or [f"GROUP:{state['request'].get('skillGroupCode', 'API_BACKEND')}"],
            pii_redacted_count=total_redacted,
        )
        return {
            "structured_sop": final_sop.model_dump(by_alias=True),
            "model_name": extracted.model_name,
            "prompt_tokens": extracted.prompt_tokens,
            "completion_tokens": extracted.completion_tokens,
            "total_tokens": extracted.total_tokens,
            "extract_latency_ms": extracted.latency_ms,
        }

    async def _dedup_search_node(self, state: EvolveState) -> dict[str, Any]:
        sop = state.get("structured_sop") or {}
        tenant_id = str(state["request"]["tenantId"])
        query_text = (
            f"{sop.get('title', '')}\n"
            f"错误码: {' '.join(sop.get('errorCodes') or [])}\n"
            f"现象: {sop.get('symptom', '')}\n"
            f"根因: {sop.get('rootCause', '')}\n"
            f"解决方案: {sop.get('resolution', '')}"
        )
        try:
            emb = await self._embedding_client.embed_texts([query_text])
            hits = self._milvus_store.search_dense_similarity(
                tenant_id=tenant_id,
                query_dense_vector=emb.vectors[0],
                doc_type="SOP_MANUAL",
                limit=3,
            )
            if not hits:
                return {
                    "dedup_action": "NEW",
                    "matched_article_id": None,
                    "similarity_score": 0.0,
                }
            top = hits[0]
            score = max(0.0, min(1.0, float(top.score)))
            action = classify_dedup_action(score)
            return {
                "dedup_action": action,
                "matched_article_id": top.article_id if action != "NEW" else None,
                "similarity_score": round(score, 4),
            }
        except Exception as exc:  # noqa: BLE001
            # 向量查重失败时降级标记 NEW 交由专家人工 Diff 审核，不丢失已提炼草稿。
            logger.warning("SOP Milvus dedup failed, defaulting to NEW: %s", exc)
            return {
                "dedup_action": "NEW",
                "matched_article_id": None,
                "similarity_score": 0.0,
            }

    async def _default_llm_extract(self, state: EvolveState) -> SopExtractionResult:
        req = state["request"]
        skill_group = str(req.get("skillGroupCode") or "API_BACKEND")
        comments_block = "\n".join(state.get("redacted_comments") or [])

        system_prompt = (
            "你是企业知识工程专家。请把已脱敏的结单故障记录提炼为标准排障 SOP，严格输出 JSON：\n"
            '- "title": 简明 SOP 标题（包含核心报错码）\n'
            '- "symptom": 故障现象描述\n'
            '- "rootCause": 根本原因分析\n'
            '- "troubleshootingSteps": 字符串数组，列出 2-5 条可复用的排查步骤\n'
            '- "resolution": 最终解决方案与预防建议\n'
            '- "errorCodes": 关键错误码数组\n'
            f'- "suggestedAclTags": 默认推荐 ["GROUP:{skill_group}"]，'
            '若涉安全/资金核心规则用 ["EXPERT"]'
        )
        user_prompt = (
            f"技能组: {skill_group}\n"
            f"标题: {state.get('redacted_title')}\n"
            f"描述: {state.get('redacted_description')}\n"
            f"报错日志: {state.get('redacted_error_log') or '(无)'}\n"
            f"排查与解决沟通记录:\n{comments_block}"
        )

        res = await self._llm_client.complete_json(
            scene="evolve",
            model_name=self._settings.llm_evolve_model,
            system_prompt=system_prompt,
            user_prompt=user_prompt,
            temperature=0.1,
        )
        data = res.data
        regex_codes = extract_error_codes(
            state.get("redacted_title"),
            state.get("redacted_description"),
            state.get("redacted_error_log"),
        )
        llm_codes = [str(c).strip() for c in (data.get("errorCodes") or []) if str(c).strip()]
        merged_codes = list(dict.fromkeys([*regex_codes, *llm_codes]))

        sop = StructuredSop(
            title=str(data.get("title") or state.get("redacted_title") or "故障排查 SOP").strip(),
            symptom=str(data.get("symptom") or state.get("redacted_description") or "").strip(),
            root_cause=str(data.get("rootCause") or "").strip(),
            troubleshooting_steps=[
                str(s).strip() for s in (data.get("troubleshootingSteps") or []) if str(s).strip()
            ],
            resolution=str(data.get("resolution") or "").strip(),
            error_codes=merged_codes,
            suggested_acl_tags=[
                str(t).strip() for t in (data.get("suggestedAclTags") or []) if str(t).strip()
            ]
            or [f"GROUP:{skill_group}"],
            pii_redacted_count=int(state.get("pii_redacted_count") or 0),
        )
        return SopExtractionResult(
            sop=sop,
            model_name=res.model_name,
            prompt_tokens=res.prompt_tokens,
            completion_tokens=res.completion_tokens,
            total_tokens=res.total_tokens,
            latency_ms=res.latency_ms,
        )

    async def run(self, request: EvolveSopRequest) -> dict[str, Any]:
        started = time.perf_counter()
        final_state = dict(
            await self._graph.ainvoke({"request": request.model_dump(by_alias=True)})
        )
        final_state["total_latency_ms"] = int((time.perf_counter() - started) * 1000)
        return final_state
