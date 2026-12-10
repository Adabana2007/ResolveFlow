"""Shared Pydantic v2 camelCase base model, ACL context, AI metadata, and error schemas."""

from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class CamelModel(BaseModel):
    """Base schema enforcing camelCase JSON wire format with snake_case Python attributes."""

    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        str_strip_whitespace=True,
    )


class ErrorResponse(CamelModel):
    """Unified error envelope returned to Java control plane."""

    error_code: str
    error_message: str
    user_message: str
    trace_id: str | None = None
    retryable: bool
    details: dict[str, Any] | None = None


class AclContext(CamelModel):
    """Authoritative ACL permissions computed by Java control plane for Pre-filter RAG."""

    tenant_id: str = Field(min_length=1)
    user_id: int
    role: Literal["CUSTOMER", "L1_AGENT", "L2_EXPERT", "ADMIN"]
    skill_group_codes: list[str] = Field(default_factory=list)
    allowed_acl_tags: list[str] = Field(default_factory=list)


class AiMeta(CamelModel):
    """Token cost, latency, and W3C trace correlation metadata for Java ai_call_log."""

    model_name: str
    prompt_tokens: int = Field(default=0, ge=0)
    completion_tokens: int = Field(default=0, ge=0)
    total_tokens: int = Field(default=0, ge=0)
    latency_ms: int = Field(default=0, ge=0)
    trace_id: str | None = None


class HealthResponse(CamelModel):
    """AI data plane liveness and dependency status."""

    status: Literal["ok", "degraded"]
    dependencies: dict[str, str]
