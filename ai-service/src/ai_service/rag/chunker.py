"""Markdown-aware parent-child chunker keeping titles and error codes attached to every child."""

from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass

_HEADING_RE = re.compile(r"(?m)^(?=#{1,3}\s+)")


@dataclass(frozen=True)
class ChildChunk:
    """Single child chunk linked to its full parent section for high-recall context lookup."""

    chunk_id: str
    parent_id: str
    child_content: str
    parent_content: str


def _short_hash(raw: str) -> str:
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:32]


def _slice_with_overlap(text: str, max_chars: int, overlap: int) -> list[str]:
    clean = text.strip()
    if len(clean) <= max_chars:
        return [clean] if clean else []

    pieces: list[str] = []
    start = 0
    step = max(1, max_chars - overlap)
    while start < len(clean):
        end = min(len(clean), start + max_chars)
        piece = clean[start:end].strip()
        if piece:
            pieces.append(piece)
        if end >= len(clean):
            break
        start += step
    return pieces


class ParentChildChunker:
    """Splits Markdown SOPs/tickets into parent sections and overlapping child retrieval chunks."""

    def __init__(
        self,
        *,
        parent_max_chars: int = 1400,
        child_max_chars: int = 320,
        child_overlap: int = 60,
    ) -> None:
        self._parent_max_chars = parent_max_chars
        self._child_max_chars = child_max_chars
        self._child_overlap = child_overlap

    def chunk_document(
        self,
        *,
        article_id: int,
        version: int,
        title: str,
        content_md: str,
    ) -> tuple[int, list[ChildChunk]]:
        """Return (parent_count, child_chunks) with deterministic 32-char SHA-256 IDs."""
        raw_sections = [s.strip() for s in _HEADING_RE.split(content_md.strip()) if s.strip()]
        if not raw_sections:
            raw_sections = [content_md.strip()]

        parents: list[str] = []
        for section in raw_sections:
            # 标题前缀拼入每个父块：避免拆出子章节后丢失报错码与文档主语导致语义漂移。
            prefixed = section if title in section else f"# {title}\n{section}"
            parents.extend(_slice_with_overlap(prefixed, self._parent_max_chars, overlap=120))

        chunks: list[ChildChunk] = []
        child_global_idx = 0
        for p_idx, parent_text in enumerate(parents):
            parent_id = _short_hash(f"{article_id}:{version}:p:{p_idx}")
            child_slices = _slice_with_overlap(
                parent_text,
                max_chars=self._child_max_chars,
                overlap=self._child_overlap,
            )
            for child_text in child_slices:
                enriched_child = child_text if title in child_text else f"[{title}] {child_text}"
                chunk_id = _short_hash(f"{article_id}:{version}:c:{child_global_idx}")
                chunks.append(
                    ChildChunk(
                        chunk_id=chunk_id,
                        parent_id=parent_id,
                        child_content=enriched_child[:4000],
                        parent_content=parent_text[:8000],
                    )
                )
                child_global_idx += 1

        return len(parents), chunks
