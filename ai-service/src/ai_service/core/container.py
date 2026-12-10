"""Dependency container wiring Milvus RAG, FastMCP, AsyncRedisSaver, and LangGraph workflows."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import Any

from fastapi import Request
from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.checkpoint.memory import MemorySaver
from langgraph.checkpoint.redis.aio import AsyncRedisSaver

from ai_service.agent.diagnose_graph import DiagnoseWorkflow, SynthesizerFn
from ai_service.agent.evolve_graph import EvolveWorkflow, SopExtractorFn
from ai_service.clients.embedding import EmbeddingClient
from ai_service.clients.java_internal import JavaInternalReadOnlyClient
from ai_service.clients.llm import LlmClient
from ai_service.clients.rerank import RerankClient
from ai_service.core.config import Settings
from ai_service.core.tracing import LangfuseObserver
from ai_service.mcp.client import ReadOnlyMcpClient
from ai_service.mcp.server import create_readonly_mcp_server
from ai_service.rag.chunker import ParentChildChunker
from ai_service.rag.milvus_store import MilvusKbStore
from ai_service.rag.retriever import AclHybridRetriever

logger = logging.getLogger(__name__)


@dataclass
class AppContainer:
    """Shared stateless service singletons bound to FastAPI app.state."""

    settings: Settings
    observer: LangfuseObserver
    embedding_client: EmbeddingClient
    llm_client: LlmClient
    rerank_client: RerankClient
    java_internal_client: JavaInternalReadOnlyClient
    chunker: ParentChildChunker
    milvus_store: MilvusKbStore
    retriever: AclHybridRetriever
    mcp_client: ReadOnlyMcpClient
    checkpointer: BaseCheckpointSaver[Any]
    diagnose_workflow: DiagnoseWorkflow
    evolve_workflow: EvolveWorkflow
    checkpointer_backend: str = "redis"

    async def startup(self) -> None:
        if isinstance(self.checkpointer, AsyncRedisSaver):
            try:
                await self.checkpointer.asetup()
            except Exception as exc:  # noqa: BLE001
                logger.warning(
                    "AsyncRedisSaver setup failed, falling back to MemorySaver: %s", exc
                )
                self.checkpointer = MemorySaver()
                self.checkpointer_backend = "memory_fallback"
                self.diagnose_workflow = DiagnoseWorkflow(
                    settings=self.settings,
                    retriever=self.retriever,
                    mcp_client=self.mcp_client,
                    llm_client=self.llm_client,
                    checkpointer=self.checkpointer,
                )

    async def close(self) -> None:
        await self.embedding_client.close()
        await self.llm_client.close()
        await self.rerank_client.close()
        await self.java_internal_client.close()
        if isinstance(self.checkpointer, AsyncRedisSaver):
            try:
                await self.checkpointer.__aexit__(None, None, None)
            except Exception as exc:  # noqa: BLE001
                logger.warning("Failed to close AsyncRedisSaver cleanly: %s", exc)
        self.milvus_store.close()
        self.observer.flush()


def build_container(
    settings: Settings,
    *,
    use_redis_checkpointer: bool = True,
    synthesizer_override: SynthesizerFn | None = None,
    extractor_override: SopExtractorFn | None = None,
) -> AppContainer:
    observer = LangfuseObserver(settings)
    embedding_client = EmbeddingClient(settings)
    llm_client = LlmClient(settings, observer)
    rerank_client = RerankClient(settings)
    java_internal_client = JavaInternalReadOnlyClient(settings)
    chunker = ParentChildChunker()
    milvus_store = MilvusKbStore(settings)
    retriever = AclHybridRetriever(
        store=milvus_store,
        embedding_client=embedding_client,
        rerank_client=rerank_client,
    )
    mcp_server = create_readonly_mcp_server(java_internal_client)
    mcp_client = ReadOnlyMcpClient(mcp_server)

    if use_redis_checkpointer:
        checkpointer: BaseCheckpointSaver[Any] = AsyncRedisSaver(
            redis_url=settings.redis_url,
            ttl={"default_ttl": 1440},
        )
        backend = "redis"
    else:
        checkpointer = MemorySaver()
        backend = "memory"

    diagnose_workflow = DiagnoseWorkflow(
        settings=settings,
        retriever=retriever,
        mcp_client=mcp_client,
        llm_client=llm_client,
        checkpointer=checkpointer,
        synthesizer=synthesizer_override,
    )
    evolve_workflow = EvolveWorkflow(
        settings=settings,
        llm_client=llm_client,
        embedding_client=embedding_client,
        milvus_store=milvus_store,
        extractor=extractor_override,
    )
    return AppContainer(
        settings=settings,
        observer=observer,
        embedding_client=embedding_client,
        llm_client=llm_client,
        rerank_client=rerank_client,
        java_internal_client=java_internal_client,
        chunker=chunker,
        milvus_store=milvus_store,
        retriever=retriever,
        mcp_client=mcp_client,
        checkpointer=checkpointer,
        diagnose_workflow=diagnose_workflow,
        evolve_workflow=evolve_workflow,
        checkpointer_backend=backend,
    )


def get_container(request: Request) -> AppContainer:
    return request.app.state.container
