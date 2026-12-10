"""LangGraph parallel diagnosis workflow with ACL-RAG, FastMCP, Redis Checkpointer, and HITL."""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any, TypedDict

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command, interrupt

from ai_service.clients.llm import LlmClient
from ai_service.core.config import Settings
from ai_service.mcp.client import ReadOnlyMcpClient
from ai_service.mcp.server import McpIdentityContext
from ai_service.rag.citation import CitationRegistry
from ai_service.rag.retriever import AclHybridRetriever
from ai_service.schemas.common import AclContext
from ai_service.schemas.kb import KbSearchRequest, KbSearchResultItem

logger = logging.getLogger(__name__)

_HIGH_RISK_TYPES = {"ESCALATE_P0", "COMPENSATION", "BATCH_CLOSE"}


class DiagnoseState(TypedDict, total=False):
    """Typed LangGraph state for parallel ACL-RAG + MCP diagnosis and HITL suspension."""

    thread_id: str
    ticket_id: int
    ticket_no: str
    customer_id: int
    title: str
    description: str
    error_log: str | None
    priority: str
    user_question: str | None
    acl_context_dict: dict[str, Any]

    # Parallel branch 1: ACL-RAG
    rag_citations: list[dict[str, Any]]
    rag_latency_ms: int
    rag_applied_filter: str

    # Parallel branch 2: FastMCP read-only tools
    mcp_tool_events: list[dict[str, Any]]
    mcp_context: dict[str, Any]
    mcp_latency_ms: int

    # Synthesis output
    diagnosis_text: str
    reply_draft: str
    suggested_high_risk: dict[str, Any] | None
    model_name: str
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int
    synth_latency_ms: int

    # HITL final output
    hitl_decision: dict[str, Any] | None
    final_status: str
    final_diagnosis: str
    final_reply_draft: str


@dataclass(frozen=True)
class SynthesisOutput:
    """Structured synthesis result returned by DashScope LLM or an injected test synthesizer."""

    diagnosis_text: str
    reply_draft: str
    high_risk_action: dict[str, Any] | None
    model_name: str
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int
    latency_ms: int


SynthesizerFn = Callable[[DiagnoseState], Awaitable[SynthesisOutput]]


def detect_policy_high_risk(state: DiagnoseState) -> dict[str, Any] | None:
    """Deterministic business guardrail detecting P0 escalation, compensation, or batch close."""
    combined_text = " ".join(
        part
        for part in [
            state.get("title") or "",
            state.get("description") or "",
            state.get("error_log") or "",
            state.get("user_question") or "",
        ]
        if part
    )
    mcp_ctx = state.get("mcp_context") or {}
    account = mcp_ctx.get("customerAccount") or {}
    health = mcp_ctx.get("servicesHealth") or {}
    tier = str(account.get("customerTier", "STANDARD")).upper()
    degraded_services = [
        str(s.get("serviceName"))
        for s in (health.get("services") or [])
        if s.get("status") != "HEALTHY"
    ]

    if "批量关闭" in combined_text or "BATCH_CLOSE" in combined_text.upper():
        return {
            "actionType": "BATCH_CLOSE",
            "reason": "检测到批量关单高危请求，必须由 L2 专家审批确认影响范围。",
            "actionPayload": {
                "ticketId": state.get("ticket_id"),
                "ticketNo": state.get("ticket_no"),
            },
        }

    if (
        "补偿" in combined_text
        or "赔付" in combined_text
        or "COMPENSATION" in combined_text.upper()
    ):
        return {
            "actionType": "COMPENSATION",
            "reason": f"涉及客户补偿/赔付诉求（客户等级={tier}），必须由 L2 专家在审批台复核批准。",
            "actionPayload": {
                "ticketId": state.get("ticket_id"),
                "customerId": state.get("customer_id"),
                "customerTier": tier,
                "degradedServices": degraded_services,
            },
        }

    if (
        tier in {"VIP", "ENTERPRISE"}
        and degraded_services
        and str(state.get("priority", "P2")).upper() != "P0"
    ):
        return {
            "actionType": "ESCALATE_P0",
            "reason": (
                f"VIP/企业客户受异常服务（{', '.join(degraded_services)}）影响，"
                "建议升级为 P0 故障并通知二线专家介入。"
            ),
            "actionPayload": {
                "ticketId": state.get("ticket_id"),
                "fromPriority": state.get("priority", "P2"),
                "targetPriority": "P0",
                "degradedServices": degraded_services,
            },
        }
    return None


class DiagnoseWorkflow:
    """Compiles and runs the LangGraph parallel diagnosis StateGraph with Redis Checkpointer."""

    def __init__(
        self,
        *,
        settings: Settings,
        retriever: AclHybridRetriever,
        mcp_client: ReadOnlyMcpClient,
        llm_client: LlmClient,
        checkpointer: BaseCheckpointSaver[Any],
        synthesizer: SynthesizerFn | None = None,
    ) -> None:
        self._settings = settings
        self._retriever = retriever
        self._mcp_client = mcp_client
        self._llm_client = llm_client
        self._synthesizer = synthesizer or self._default_llm_synthesize
        self._graph = self._build_graph().compile(checkpointer=checkpointer)

    def _build_graph(self) -> StateGraph:
        builder: StateGraph = StateGraph(DiagnoseState)
        builder.add_node("acl_rag", self._acl_rag_node)
        builder.add_node("mcp_tools", self._mcp_tools_node)
        builder.add_node("synthesize", self._synthesize_node)
        builder.add_node("hitl_gate", self._hitl_gate_node)

        # 并行扇出：ACL-RAG 知识库检索与 FastMCP 只读业务工具并发执行，降低端到端首字延迟。
        builder.add_edge(START, "acl_rag")
        builder.add_edge(START, "mcp_tools")
        builder.add_edge("acl_rag", "synthesize")
        builder.add_edge("mcp_tools", "synthesize")
        builder.add_edge("synthesize", "hitl_gate")
        builder.add_edge("hitl_gate", END)
        return builder

    async def _acl_rag_node(self, state: DiagnoseState) -> dict[str, Any]:
        started = time.perf_counter()
        acl = AclContext.model_validate(state["acl_context_dict"])
        query = "\n".join(
            p
            for p in [
                state.get("title"),
                state.get("error_log"),
                state.get("user_question"),
                (state.get("description") or "")[:300],
            ]
            if p
        )
        try:
            resp = await self._retriever.search(
                KbSearchRequest(query=query, acl_context=acl, top_k=4, use_rerank=True)
            )
            citations = [item.model_dump(by_alias=True) for item in resp.results]
            applied_filter = resp.applied_filter_expr
        except Exception as exc:  # noqa: BLE001
            # 知识检索失败时 fail-open 保留 MCP 排查结论，不阻断整个诊断工作流。
            logger.warning("acl_rag_node failed (fail-open): %s", exc)
            citations = []
            applied_filter = "RAG_UNAVAILABLE"

        return {
            "rag_citations": citations,
            "rag_applied_filter": applied_filter,
            "rag_latency_ms": int((time.perf_counter() - started) * 1000),
        }

    async def _mcp_tools_node(self, state: DiagnoseState) -> dict[str, Any]:
        started = time.perf_counter()
        acl = AclContext.model_validate(state["acl_context_dict"])
        identity = McpIdentityContext(
            tenant_id=acl.tenant_id,
            operator_id=acl.user_id,
            role=acl.role,
        )
        customer_id = int(state["customer_id"])

        account_res, tickets_res, health_res = await asyncio.gather(
            self._mcp_client.call_readonly_tool(
                identity=identity,
                tool_name="get_customer_account",
                arguments={"customer_id": customer_id},
            ),
            self._mcp_client.call_readonly_tool(
                identity=identity,
                tool_name="get_customer_tickets",
                arguments={"customer_id": customer_id, "limit": 5},
            ),
            self._mcp_client.call_readonly_tool(
                identity=identity,
                tool_name="get_services_health",
                arguments={},
            ),
        )

        tool_events = [
            {
                "toolName": res.tool_name,
                "status": res.status,
                "summary": res.summary,
                "latencyMs": res.latency_ms,
            }
            for res in (account_res, tickets_res, health_res)
        ]
        return {
            "mcp_tool_events": tool_events,
            "mcp_context": {
                "customerAccount": account_res.payload,
                "customerTickets": tickets_res.payload,
                "servicesHealth": health_res.payload,
            },
            "mcp_latency_ms": int((time.perf_counter() - started) * 1000),
        }

    async def _synthesize_node(self, state: DiagnoseState) -> dict[str, Any]:
        output = await self._synthesizer(state)
        # 策略兜底与模型建议合并：确保高危动作绝不会因 LLM 漏检而绕过人工审批。
        high_risk = output.high_risk_action or detect_policy_high_risk(state)
        if high_risk is not None and high_risk.get("actionType") not in _HIGH_RISK_TYPES:
            high_risk = None

        return {
            "diagnosis_text": output.diagnosis_text,
            "reply_draft": output.reply_draft,
            "suggested_high_risk": high_risk,
            "model_name": output.model_name,
            "prompt_tokens": output.prompt_tokens,
            "completion_tokens": output.completion_tokens,
            "total_tokens": output.total_tokens,
            "synth_latency_ms": output.latency_ms,
        }

    async def _hitl_gate_node(self, state: DiagnoseState) -> dict[str, Any]:
        high_risk = state.get("suggested_high_risk")
        base_diag = state.get("diagnosis_text", "")
        base_draft = state.get("reply_draft", "")

        if not high_risk:
            return {
                "final_status": "COMPLETED",
                "final_diagnosis": base_diag,
                "final_reply_draft": base_draft,
            }

        # 触发 LangGraph 原生 interrupt()：挂起当前节点并将全量状态持久化至 Redis Checkpointer。
        resume_payload = interrupt(high_risk)
        decision_str = str((resume_payload or {}).get("decision", "REJECTED")).upper()
        comment = str((resume_payload or {}).get("decisionComment") or "").strip()
        action_type = str(high_risk.get("actionType", ""))

        if decision_str == "APPROVED":
            final_diag = (
                f"{base_diag}\n\n[HITL 审批已通过] 动作 `{action_type}` 已获二线专家批准"
                + (f"（批复：{comment}）" if comment else "")
                + "，可按既定预案执行。"
            )
            final_draft = (
                f"{base_draft}\n\n补充说明：我们已为您完成内部加急审批（{action_type}），"
                "二线专家正在同步跟进处置。"
            )
            return {
                "hitl_decision": resume_payload,
                "final_status": "COMPLETED",
                "final_diagnosis": final_diag,
                "final_reply_draft": final_draft,
            }

        final_diag = (
            f"{base_diag}\n\n[HITL 审批已驳回] 高危动作 `{action_type}` 未获批准"
            + (f"（原因：{comment}）" if comment else "")
            + "，请按标准排查路径继续跟进。"
        )
        return {
            "hitl_decision": resume_payload,
            "final_status": "REJECTED_HANDLED",
            "final_diagnosis": final_diag,
            "final_reply_draft": base_draft,
        }

    async def _default_llm_synthesize(self, state: DiagnoseState) -> SynthesisOutput:
        citation_models = [
            KbSearchResultItem.model_validate(item) for item in (state.get("rag_citations") or [])
        ]
        registry = CitationRegistry(citation_models)
        rag_block = registry.format_prompt_context()

        system_prompt = (
            "你是 ResolveFlow 企业技术支持诊断 Copilot。"
            "基于给定的 ACL-RAG 知识证据和 MCP 实时业务事实，严格输出 JSON 对象：\n"
            '- "diagnosis": 中文根因分析与分步排查建议，'
            "引用证据必须使用 [S1]/[S2] 标注，严禁编造不存在的引用\n"
            '- "replyDraft": 可直接发送给客户的礼貌、专业回复草稿（严禁泄露内部专家文档细节）\n'
            '- "highRiskAction": 若需升 P0/发放补偿/批量关单则输出 '
            '{"actionType":"ESCALATE_P0|COMPENSATION|BATCH_CLOSE",'
            '"reason":"...","actionPayload":{}}, 否则为 null'
        )
        user_prompt = (
            f"工单号: {state.get('ticket_no')} | 优先级: {state.get('priority')}\n"
            f"标题: {state.get('title')}\n"
            f"描述: {state.get('description')}\n"
            f"报错日志: {state.get('error_log') or '(无)'}\n"
            f"客服追加提问: {state.get('user_question') or '(无)'}\n\n"
            f"=== MCP 只读实时业务上下文 ===\n{state.get('mcp_context')}\n\n"
            f"=== ACL-RAG 知识依据 ===\n{rag_block}"
        )
        res = await self._llm_client.complete_json(
            scene="diagnose",
            model_name=self._settings.llm_diagnose_model,
            system_prompt=system_prompt,
            user_prompt=user_prompt,
            temperature=0.2,
        )
        data = res.data
        high_risk = data.get("highRiskAction")
        return SynthesisOutput(
            diagnosis_text=str(data.get("diagnosis") or "").strip(),
            reply_draft=str(data.get("replyDraft") or "").strip(),
            high_risk_action=high_risk if isinstance(high_risk, dict) else None,
            model_name=res.model_name,
            prompt_tokens=res.prompt_tokens,
            completion_tokens=res.completion_tokens,
            total_tokens=res.total_tokens,
            latency_ms=res.latency_ms,
        )

    async def stream_updates(
        self,
        initial_state: DiagnoseState,
        thread_id: str,
    ):
        """Yield node-level LangGraph updates (including __interrupt__) under thread_id."""
        config = {"configurable": {"thread_id": thread_id}}
        async for chunk in self._graph.astream(initial_state, config=config, stream_mode="updates"):
            yield chunk

    async def get_state_values(self, thread_id: str) -> dict[str, Any]:
        config = {"configurable": {"thread_id": thread_id}}
        snapshot = await self._graph.aget_state(config)
        return dict(snapshot.values or {}) if snapshot else {}

    async def resume_approval(
        self,
        *,
        thread_id: str,
        decision: str,
        approver_id: int,
        decision_comment: str | None,
    ) -> dict[str, Any]:
        """Resume a suspended HITL workflow strictly via LangGraph Command(resume=...)."""
        config = {"configurable": {"thread_id": thread_id}}
        snapshot = await self._graph.aget_state(config)
        if not snapshot or not snapshot.next:
            raise LookupError(f"No suspended LangGraph thread found for threadId={thread_id}")

        # 规范 HITL 恢复：严禁传普通 dict 覆写状态，必须使用 Command(resume=...) 唤醒 interrupt()。
        resume_cmd = Command(
            resume={
                "decision": decision,
                "approverId": approver_id,
                "decisionComment": decision_comment,
            }
        )
        return dict(await self._graph.ainvoke(resume_cmd, config=config))
