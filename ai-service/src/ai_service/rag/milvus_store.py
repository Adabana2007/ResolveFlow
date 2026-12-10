"""Milvus 2.6 collection lifecycle, atomic version publishing, and Pre-filter Hybrid search."""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass
from typing import Any

from pymilvus import (
    AnnSearchRequest,
    DataType,
    Function,
    FunctionType,
    MilvusClient,
    RRFRanker,
)

from ai_service.core.config import Settings
from ai_service.rag.chunker import ChildChunk

logger = logging.getLogger(__name__)

_SAFE_TOKEN_RE = re.compile(r"^[A-Za-z0-9_:\-]+$")


def sanitize_filter_token(value: str, field_name: str) -> str:
    """Validate scalar filter tokens to eliminate Milvus expression injection."""
    cleaned = value.strip()
    if not cleaned or not _SAFE_TOKEN_RE.match(cleaned):
        raise ValueError(f"Unsafe filter token for {field_name}: {value!r}")
    return cleaned


def build_acl_filter_expr(
    *,
    tenant_id: str,
    allowed_acl_tags: list[str],
    doc_type: str | None = None,
) -> str:
    """Build strict Milvus Pre-filter expression enforcing tenant, active version, and ACL tags."""
    safe_tenant = sanitize_filter_token(tenant_id, "tenant_id")
    safe_tags = [sanitize_filter_token(tag, "acl_tags") for tag in allowed_acl_tags]
    if not safe_tags:
        raise ValueError("allowed_acl_tags must not be empty")

    quoted_tags = ", ".join(f'"{tag}"' for tag in safe_tags)
    clauses = [
        f'tenant_id == "{safe_tenant}"',
        "is_active == true",
        f"array_contains_any(acl_tags, [{quoted_tags}])",
    ]
    if doc_type:
        safe_doc_type = sanitize_filter_token(doc_type, "doc_type")
        clauses.append(f'doc_type == "{safe_doc_type}"')
    return " and ".join(clauses)


@dataclass(frozen=True)
class RawHit:
    """Normalized Milvus hit before optional reranking and citation numbering."""

    chunk_id: str
    parent_id: str
    article_id: int
    source_ticket_id: int | None
    doc_type: str
    version: int
    title: str
    child_content: str
    parent_content: str
    acl_tags: list[str]
    score: float


class MilvusKbStore:
    """Manages resolveflow_kb schema (Dense 1024 + built-in BM25 Sparse + ACL inverted index)."""

    def __init__(self, settings: Settings, collection_name: str | None = None) -> None:
        self._settings = settings
        self._collection_name = collection_name or settings.milvus_collection
        self._milvus_client: MilvusClient | None = None

    @property
    def _client(self) -> MilvusClient:
        # 延迟建立 Milvus gRPC 连接，避免应用启动强依赖外部向量库在线并确保纯单测离线可执行。
        if self._milvus_client is None:
            self._milvus_client = MilvusClient(uri=self._settings.milvus_uri)
        return self._milvus_client

    @property
    def collection_name(self) -> str:
        return self._collection_name

    def ping(self) -> bool:
        try:
            self._client.list_collections()
            return True
        except Exception as exc:  # noqa: BLE001
            logger.warning("Milvus ping failed: %s", exc)
            return False

    def ensure_collection(self) -> None:
        """Idempotently create resolveflow_kb with BM25 and ACL scalar indexes, then load."""
        if not self._client.has_collection(self._collection_name):
            schema = self._client.create_schema(auto_id=False, enable_dynamic_field=False)
            schema.add_field("chunk_id", DataType.VARCHAR, is_primary=True, max_length=32)
            schema.add_field("tenant_id", DataType.VARCHAR, max_length=64)
            schema.add_field("doc_type", DataType.VARCHAR, max_length=32)
            schema.add_field("article_id", DataType.INT64)
            schema.add_field("source_ticket_id", DataType.INT64)
            schema.add_field("version", DataType.INT32)
            schema.add_field("is_active", DataType.BOOL)
            schema.add_field(
                "acl_tags",
                DataType.ARRAY,
                element_type=DataType.VARCHAR,
                max_capacity=16,
                max_length=64,
            )
            schema.add_field("parent_id", DataType.VARCHAR, max_length=32)
            schema.add_field("title", DataType.VARCHAR, max_length=256)
            # 启用中文分词器并挂载内置 BM25 函数：同时精确切分中文排障词与英文报错码。
            schema.add_field(
                "content",
                DataType.VARCHAR,
                max_length=4096,
                enable_analyzer=True,
                analyzer_params={"type": "chinese"},
            )
            schema.add_field("parent_content", DataType.VARCHAR, max_length=8192)
            schema.add_field(
                "dense_vector",
                DataType.FLOAT_VECTOR,
                dim=self._settings.embedding_dimensions,
            )
            schema.add_field("sparse_vector", DataType.SPARSE_FLOAT_VECTOR)

            bm25_fn = Function(
                name="content_bm25_fn",
                input_field_names=["content"],
                output_field_names=["sparse_vector"],
                function_type=FunctionType.BM25,
            )
            schema.add_function(bm25_fn)

            index_params = self._client.prepare_index_params()
            index_params.add_index(
                field_name="dense_vector",
                index_type="HNSW",
                metric_type="COSINE",
                params={"M": 16, "efConstruction": 128},
            )
            index_params.add_index(
                field_name="sparse_vector",
                index_type="SPARSE_INVERTED_INDEX",
                metric_type="BM25",
            )
            # 标量倒排索引加速 Pre-filter ACL 与多租户过滤，避免后置过滤造成 TopK 召回空洞。
            index_params.add_index(field_name="tenant_id", index_type="INVERTED")
            index_params.add_index(field_name="doc_type", index_type="INVERTED")
            index_params.add_index(field_name="is_active", index_type="INVERTED")
            index_params.add_index(field_name="acl_tags", index_type="INVERTED")

            self._client.create_collection(
                collection_name=self._collection_name,
                schema=schema,
                index_params=index_params,
                consistency_level="Strong",
            )
            logger.info("Created Milvus collection '%s'", self._collection_name)

        self._client.load_collection(self._collection_name)

    def publish_article_version(
        self,
        *,
        tenant_id: str,
        article_id: int,
        version: int,
        doc_type: str,
        title: str,
        acl_tags: list[str],
        source_ticket_id: int | None,
        chunks: list[ChildChunk],
        dense_vectors: list[list[float]],
    ) -> int:
        """Write new version chunks as active, then clean stale versions to avoid search gaps."""
        self.ensure_collection()
        safe_tenant = sanitize_filter_token(tenant_id, "tenant_id")
        safe_tags = [sanitize_filter_token(t, "acl_tags") for t in acl_tags]

        rows: list[dict[str, Any]] = []
        for chunk, vector in zip(chunks, dense_vectors, strict=True):
            rows.append(
                {
                    "chunk_id": chunk.chunk_id,
                    "tenant_id": safe_tenant,
                    "doc_type": doc_type,
                    "article_id": int(article_id),
                    "source_ticket_id": (
                        int(source_ticket_id) if source_ticket_id is not None else 0
                    ),
                    "version": int(version),
                    "is_active": True,
                    "acl_tags": safe_tags,
                    "parent_id": chunk.parent_id,
                    "title": title[:250],
                    "content": chunk.child_content,
                    "parent_content": chunk.parent_content,
                    "dense_vector": vector,
                }
            )

        # 先写入新版本并激活再清理旧版本：保证知识更新窗口内检索不断档。
        self._client.upsert(collection_name=self._collection_name, data=rows)

        old_filter = (
            f'tenant_id == "{safe_tenant}" and article_id == {int(article_id)} '
            f"and version != {int(version)}"
        )
        old_rows = self._client.query(
            collection_name=self._collection_name,
            filter=old_filter,
            output_fields=["chunk_id"],
            consistency_level="Strong",
        )
        cleaned = 0
        if old_rows:
            old_ids = [row["chunk_id"] for row in old_rows]
            self._client.delete(collection_name=self._collection_name, ids=old_ids)
            cleaned = len(old_ids)

        # 不在单次发布路径调用 flush()：避免频繁封段引发秒级阻塞，靠 Strong 一致性立即可见。
        return cleaned

    def delete_article_chunks(self, *, tenant_id: str, article_id: int) -> int:
        """Delete Milvus chunks for an archived article so outdated SOPs are never recalled."""
        self.ensure_collection()
        safe_tenant = sanitize_filter_token(tenant_id, "tenant_id")
        rows = self._client.query(
            collection_name=self._collection_name,
            filter=f'tenant_id == "{safe_tenant}" and article_id == {int(article_id)}',
            output_fields=["chunk_id"],
            consistency_level="Strong",
        )
        if not rows:
            return 0
        ids = [row["chunk_id"] for row in rows]
        self._client.delete(collection_name=self._collection_name, ids=ids)
        return len(ids)

    def hybrid_search(
        self,
        *,
        query_text: str,
        query_dense_vector: list[float],
        filter_expr: str,
        limit: int = 10,
    ) -> list[RawHit]:
        """Run Pre-filtered Dense + BM25 hybrid search fused by RRF, deduped by parent."""
        self.ensure_collection()
        candidate_k = max(limit * 3, 15)

        dense_req = AnnSearchRequest(
            data=[query_dense_vector],
            anns_field="dense_vector",
            param={"metric_type": "COSINE", "params": {"ef": 64}},
            limit=candidate_k,
            expr=filter_expr,
        )
        sparse_req = AnnSearchRequest(
            data=[query_text],
            anns_field="sparse_vector",
            param={"metric_type": "BM25"},
            limit=candidate_k,
            expr=filter_expr,
        )

        output_fields = [
            "chunk_id",
            "parent_id",
            "article_id",
            "source_ticket_id",
            "doc_type",
            "version",
            "title",
            "content",
            "parent_content",
            "acl_tags",
        ]
        raw_results = self._client.hybrid_search(
            collection_name=self._collection_name,
            reqs=[dense_req, sparse_req],
            ranker=RRFRanker(k=60),
            limit=candidate_k,
            output_fields=output_fields,
            consistency_level="Strong",
        )

        hits = raw_results[0] if raw_results else []
        # 按 parent_id 去重保留最高分子块：防止同一篇长文档的多个相邻切片霸占全部 TopK 名额。
        deduped: list[RawHit] = []
        seen_parents: set[str] = set()
        for hit in hits:
            entity = hit.get("entity") or {}
            parent_id = str(entity.get("parent_id", ""))
            if parent_id in seen_parents:
                continue
            seen_parents.add(parent_id)
            raw_source_id = int(entity.get("source_ticket_id") or 0)
            deduped.append(
                RawHit(
                    chunk_id=str(entity.get("chunk_id", "")),
                    parent_id=parent_id,
                    article_id=int(entity.get("article_id", 0)),
                    source_ticket_id=raw_source_id if raw_source_id > 0 else None,
                    doc_type=str(entity.get("doc_type", "")),
                    version=int(entity.get("version", 1)),
                    title=str(entity.get("title", "")),
                    child_content=str(entity.get("content", "")),
                    parent_content=str(entity.get("parent_content", "")),
                    acl_tags=list(entity.get("acl_tags") or []),
                    score=float(hit.get("distance", 0.0)),
                )
            )
            if len(deduped) >= limit:
                break
        return deduped

    def search_dense_similarity(
        self,
        *,
        tenant_id: str,
        query_dense_vector: list[float],
        doc_type: str = "SOP_MANUAL",
        limit: int = 3,
    ) -> list[RawHit]:
        """Search by pure COSINE dense similarity (0..1) for SOP deduplication thresholds."""
        self.ensure_collection()
        safe_tenant = sanitize_filter_token(tenant_id, "tenant_id")
        safe_doc_type = sanitize_filter_token(doc_type, "doc_type")
        filter_expr = (
            f'tenant_id == "{safe_tenant}" and is_active == true '
            f'and doc_type == "{safe_doc_type}"'
        )
        output_fields = [
            "chunk_id",
            "parent_id",
            "article_id",
            "source_ticket_id",
            "doc_type",
            "version",
            "title",
            "content",
            "parent_content",
            "acl_tags",
        ]
        # 查重分级 (<0.78 / 0.78-0.92 / >0.92) 依赖真实余弦相似度，不能用无量纲 RRF 排名分替代。
        raw_results = self._client.search(
            collection_name=self._collection_name,
            data=[query_dense_vector],
            anns_field="dense_vector",
            search_params={"metric_type": "COSINE", "params": {"ef": 64}},
            filter=filter_expr,
            limit=limit,
            output_fields=output_fields,
            consistency_level="Strong",
        )
        hits = raw_results[0] if raw_results else []
        results: list[RawHit] = []
        for hit in hits:
            entity = hit.get("entity") or {}
            raw_source_id = int(entity.get("source_ticket_id") or 0)
            results.append(
                RawHit(
                    chunk_id=str(entity.get("chunk_id", "")),
                    parent_id=str(entity.get("parent_id", "")),
                    article_id=int(entity.get("article_id", 0)),
                    source_ticket_id=raw_source_id if raw_source_id > 0 else None,
                    doc_type=str(entity.get("doc_type", "")),
                    version=int(entity.get("version", 1)),
                    title=str(entity.get("title", "")),
                    child_content=str(entity.get("content", "")),
                    parent_content=str(entity.get("parent_content", "")),
                    acl_tags=list(entity.get("acl_tags") or []),
                    score=float(hit.get("distance", 0.0)),
                )
            )
        return results

    def search_dense_with_filter(
        self,
        *,
        query_dense_vector: list[float],
        filter_expr: str,
        limit: int = 10,
    ) -> list[RawHit]:
        """Run Pre-filtered dense-only COSINE search (used for V1 ablation baseline)."""
        self.ensure_collection()
        output_fields = [
            "chunk_id",
            "parent_id",
            "article_id",
            "source_ticket_id",
            "doc_type",
            "version",
            "title",
            "content",
            "parent_content",
            "acl_tags",
        ]
        raw_results = self._client.search(
            collection_name=self._collection_name,
            data=[query_dense_vector],
            anns_field="dense_vector",
            search_params={"metric_type": "COSINE", "params": {"ef": 64}},
            filter=filter_expr,
            limit=limit,
            output_fields=output_fields,
            consistency_level="Strong",
        )
        hits = raw_results[0] if raw_results else []
        results: list[RawHit] = []
        for hit in hits:
            entity = hit.get("entity") or {}
            raw_source_id = int(entity.get("source_ticket_id") or 0)
            results.append(
                RawHit(
                    chunk_id=str(entity.get("chunk_id", "")),
                    parent_id=str(entity.get("parent_id", "")),
                    article_id=int(entity.get("article_id", 0)),
                    source_ticket_id=raw_source_id if raw_source_id > 0 else None,
                    doc_type=str(entity.get("doc_type", "")),
                    version=int(entity.get("version", 1)),
                    title=str(entity.get("title", "")),
                    child_content=str(entity.get("content", "")),
                    parent_content=str(entity.get("parent_content", "")),
                    acl_tags=list(entity.get("acl_tags") or []),
                    score=float(hit.get("distance", 0.0)),
                )
            )
        return results

    def drop_collection(self) -> None:
        if self._client.has_collection(self._collection_name):
            self._client.drop_collection(self._collection_name)

    def close(self) -> None:
        if self._milvus_client is not None:
            self._milvus_client.close()
            self._milvus_client = None
