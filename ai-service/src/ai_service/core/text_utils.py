"""Pure text extraction helpers shared across API and Agent layers without circular imports."""

from __future__ import annotations

import re

_ERROR_CODE_RE = re.compile(r"\b(?:ERR_[A-Z0-9_]+|SQLSTATE\s+[A-Z0-9]{5}|HTTP\s+[45]\d{2})\b")


def extract_error_codes(*parts: str | None) -> list[str]:
    """Deterministically extract structured error codes from ticket title, description, and logs."""
    joined = "\n".join(p for p in parts if p)
    seen: list[str] = []
    for code in _ERROR_CODE_RE.findall(joined):
        normalized = code.strip()
        if normalized not in seen:
            seen.append(normalized)
    return seen
