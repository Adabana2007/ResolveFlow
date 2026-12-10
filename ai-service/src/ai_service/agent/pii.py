"""Deterministic PII redaction engine run before LLM extraction and again before SOP output."""

from __future__ import annotations

import re

# 顺序敏感：长模式（JWT/Bearer/API Key/身份证/银行卡）优先于短数字匹配，避免部分残留。
_PII_PATTERNS: list[tuple[str, re.Pattern[str], str]] = [
    (
        "jwt",
        re.compile(r"\beyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\b"),
        "[JWT_REDACTED]",
    ),
    (
        "bearer",
        re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._\-]{12,}\b"),
        "Bearer [TOKEN_REDACTED]",
    ),
    (
        "api_key",
        re.compile(r"\b(?:sk|pk|ak)-[A-Za-z0-9_\-]{8,}\b"),
        "[SECRET_REDACTED]",
    ),
    (
        "email",
        re.compile(r"\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b"),
        "[EMAIL_REDACTED]",
    ),
    (
        "cn_id",
        re.compile(r"(?<!\d)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?!\d)"),
        "[ID_REDACTED]",
    ),
    (
        "cn_phone",
        re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)"),
        "[PHONE_REDACTED]",
    ),
    (
        "card_or_account",
        re.compile(r"(?<!\d)\d{16,19}(?!\d)"),
        "[ACCOUNT_REDACTED]",
    ),
    (
        "order_or_merchant",
        re.compile(r"\b(?:ORD|MCH|TXN|PAY)[-_]?\d{6,}\b"),
        "[ORDER_ID_REDACTED]",
    ),
    (
        "ipv4",
        re.compile(
            r"\b(?!127\.0\.0\.1\b)(?!0\.0\.0\.0\b)"
            r"(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}"
            r"(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\b"
        ),
        "[IP_REDACTED]",
    ),
]


def redact_pii(text: str | None) -> tuple[str, int]:
    """Return (redacted_text, replacement_count) stripping personal and secret patterns."""
    if not text:
        return "", 0
    current = text
    total_hits = 0
    for _, pattern, replacement in _PII_PATTERNS:
        current, count = pattern.subn(replacement, current)
        total_hits += count
    return current, total_hits
