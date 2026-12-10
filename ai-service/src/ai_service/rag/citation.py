"""Citation reference assignment ([S1], [S2]) and hallucination-safe lookup helper."""

from __future__ import annotations

import re

from ai_service.schemas.kb import KbSearchResultItem

_CITATION_RE = re.compile(r"\[(S\d+)\]")


class CitationRegistry:
    """Assigns sequential [S1]..[Sn] markers and validates citations referenced in LLM answers."""

    def __init__(self, items: list[KbSearchResultItem]) -> None:
        self._by_ref: dict[str, KbSearchResultItem] = {item.ref_id: item for item in items}
        self._items = list(items)

    def format_prompt_context(self) -> str:
        """Render parent contexts with [S1] tags for grounded LLM synthesis."""
        if not self._items:
            return "(无匹配知识库依据)"
        blocks: list[str] = []
        for item in self._items:
            tags = ", ".join(item.acl_tags)
            blocks.append(
                f"[{item.ref_id}] 标题: {item.title} | 类型: {item.doc_type} | ACL: {tags}\n"
                f"{item.parent_context}"
            )
        return "\n\n---\n\n".join(blocks)

    def resolve_cited_items(self, answer_text: str) -> list[KbSearchResultItem]:
        """Return only real retrieved items actually cited in answer_text, preserving order."""
        seen: set[str] = set()
        resolved: list[KbSearchResultItem] = []
        for ref_id in _CITATION_RE.findall(answer_text or ""):
            if ref_id in seen:
                continue
            item = self._by_ref.get(ref_id)
            if item is not None:
                seen.add(ref_id)
                resolved.append(item)
        return resolved

    def find_invalid_citations(self, answer_text: str) -> list[str]:
        """Detect hallucinated citation markers such as [S99] not present in retrieved evidence."""
        return sorted(
            {
                ref_id
                for ref_id in _CITATION_RE.findall(answer_text or "")
                if ref_id not in self._by_ref
            }
        )
