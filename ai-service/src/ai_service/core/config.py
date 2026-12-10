"""Application settings loaded from environment variables and local compose .env."""

from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict

_DEFAULT_ENV_FILE = Path(__file__).resolve().parents[4] / "deploy" / "compose" / ".env"


class Settings(BaseSettings):
    """Strongly typed runtime settings for the stateless AI data plane."""

    model_config = SettingsConfigDict(
        env_file=str(_DEFAULT_ENV_FILE) if _DEFAULT_ENV_FILE.exists() else None,
        env_file_encoding="utf-8",
        extra="ignore",
    )

    service_name: str = "resolveflow-ai-service"
    ai_internal_token: str = "resolveflow_local_dev_internal_token_2026"

    # Milvus 2.6 vector store
    milvus_host: str = "127.0.0.1"
    milvus_port: int = 19530
    milvus_collection: str = "resolveflow_kb"

    # Redis 8 (LangGraph Checkpointer & ephemeral caches)
    redis_host: str = "127.0.0.1"
    redis_port: int = 6379
    redis_password: str = "resolveflow_dev_redis_2026"

    # DashScope (Alibaba Cloud BaiLian)
    dashscope_api_key: str = "sk-fill-your-dashscope-key-here"
    dashscope_base_url: str = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    dashscope_rerank_url: str = (
        "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank"
    )
    llm_triage_model: str = "qwen-turbo"
    llm_diagnose_model: str = "qwen-plus"
    llm_evolve_model: str = "qwen-plus"
    embedding_model: str = "text-embedding-v3"
    embedding_dimensions: int = 1024
    rerank_model: str = "gte-rerank-v2"
    llm_timeout_seconds: float = 12.0

    # Langfuse v2 observability
    langfuse_host: str = "http://127.0.0.1:3000"
    langfuse_public_key: str = "pk-lf-local-placeholder"
    langfuse_secret_key: str = "sk-lf-local-placeholder"

    # Java Control Plane internal read-only base URL (for Phase 3 FastMCP tools)
    java_internal_base_url: str = "http://127.0.0.1:8080"

    @property
    def milvus_uri(self) -> str:
        return f"http://{self.milvus_host}:{self.milvus_port}"

    @property
    def redis_url(self) -> str:
        if self.redis_password:
            return f"redis://:{self.redis_password}@{self.redis_host}:{self.redis_port}/0"
        return f"redis://{self.redis_host}:{self.redis_port}/0"

    @property
    def has_real_dashscope_key(self) -> bool:
        key = (self.dashscope_api_key or "").strip()
        return key.startswith("sk-") and "change-me" not in key and "fill-your" not in key

    @property
    def has_real_langfuse_keys(self) -> bool:
        pk = (self.langfuse_public_key or "").strip()
        sk = (self.langfuse_secret_key or "").strip()
        return (
            pk.startswith("pk-lf-")
            and sk.startswith("sk-lf-")
            and "placeholder" not in pk
            and "change-me" not in pk
        )


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
