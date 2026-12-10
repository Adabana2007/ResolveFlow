#!/usr/bin/env python3
"""Phase 0 acceptance verification script for ResolveFlow.

Checks:
1. Repository structure & .gitignore secret isolation (deploy/compose/.env ignored).
2. OpenAPI 3.1 internal contract structure & required paths.
3. Seed knowledge corpus count (30-50), skill group coverage, ACL coverage, and zero raw PII.
4. Optional live middleware health check (--check-docker): all 7 containers healthy,
   PostgreSQL dual databases (resolveflow + langfuse), Redis 8 search/ReJSON modules,
   Milvus /healthz, and Langfuse /api/public/health.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

REQUIRED_OPENAPI_PATHS = [
    "/healthz",
    "/v1/ai/triage",
    "/v1/ai/diagnose/stream",
    "/v1/ai/approvals/{threadId}/resume",
    "/v1/ai/evolve/sop",
    "/v1/ai/kb/publish",
    "/internal/mcp/customers/{customerId}/tickets",
    "/internal/mcp/customers/{customerId}/account",
    "/internal/mcp/services/health",
]

REQUIRED_SKILL_GROUPS = {
    "AUTH_ACCOUNT",
    "PAYMENT_BILLING",
    "API_BACKEND",
    "INFRA_DEPLOY",
}

REQUIRED_ACL_SCOPES = {"PUBLIC", "GROUP", "EXPERT"}

EXPECTED_CONTAINERS = [
    "resolveflow-postgres-1",
    "resolveflow-redis-1",
    "resolveflow-rabbitmq-1",
    "resolveflow-etcd-1",
    "resolveflow-milvus-minio-1",
    "resolveflow-milvus-1",
    "resolveflow-langfuse-1",
]


def assert_ok(condition: bool, message: str) -> None:
    if not condition:
        print(f"[FAIL] {message}", file=sys.stderr)
        sys.exit(1)
    print(f"[PASS] {message}")


def check_git_safety() -> None:
    env_file = ROOT / "deploy" / "compose" / ".env"
    assert_ok(env_file.exists(), "Local deploy/compose/.env exists for development")
    res = subprocess.run(
        ["git", "check-ignore", "-q", "deploy/compose/.env"],
        cwd=ROOT,
        check=False,
    )
    assert_ok(res.returncode == 0, ".gitignore blocks deploy/compose/.env from Git")

    res_data = subprocess.run(
        ["git", "check-ignore", "-q", "data/pgsql"],
        cwd=ROOT,
        check=False,
    )
    assert_ok(res_data.returncode == 0, ".gitignore blocks data/ runtime volumes")

    res_seed = subprocess.run(
        ["git", "check-ignore", "-q", "ai-service/knowledge/seed/sop_manuals.json"],
        cwd=ROOT,
        check=False,
    )
    assert_ok(res_seed.returncode != 0, "Seed corpus under ai-service/knowledge/seed/ is tracked by Git")


def check_openapi_contract() -> None:
    contract_path = ROOT / "contracts" / "ai-internal-openapi.yaml"
    assert_ok(contract_path.exists(), "contracts/ai-internal-openapi.yaml exists")
    text = contract_path.read_text(encoding="utf-8")

    # Try PyYAML if available; otherwise perform structural validation cleanly.
    try:
        import yaml  # type: ignore

        doc = yaml.safe_load(text)
        assert_ok(doc.get("openapi") == "3.1.0", "OpenAPI version is 3.1.0 (YAML parsed)")
        paths = set((doc.get("paths") or {}).keys())
        missing = [p for p in REQUIRED_OPENAPI_PATHS if p not in paths]
        assert_ok(not missing, f"All {len(REQUIRED_OPENAPI_PATHS)} required OpenAPI paths present")
        schemas = set(((doc.get("components") or {}).get("schemas") or {}).keys())
        for required_schema in ["ErrorResponse", "AclContext", "AiMeta", "TriageResponse", "EvolveSopResponse"]:
            assert_ok(required_schema in schemas, f"OpenAPI schema '{required_schema}' defined")
    except ModuleNotFoundError:
        assert_ok("openapi: 3.1.0" in text, "OpenAPI version is 3.1.0 (structural check)")
        missing = [p for p in REQUIRED_OPENAPI_PATHS if f"  {p}:" not in text]
        assert_ok(not missing, f"All {len(REQUIRED_OPENAPI_PATHS)} required OpenAPI paths present")


def check_seed_corpus() -> None:
    sop_path = ROOT / "ai-service" / "knowledge" / "seed" / "sop_manuals.json"
    tkt_path = ROOT / "ai-service" / "knowledge" / "seed" / "resolved_tickets.json"
    assert_ok(sop_path.exists() and tkt_path.exists(), "Both seed corpus JSON files exist")

    sops = json.loads(sop_path.read_text(encoding="utf-8"))
    tickets = json.loads(tkt_path.read_text(encoding="utf-8"))
    all_docs = sops + tickets

    assert_ok(30 <= len(all_docs) <= 50, f"Seed corpus size={len(all_docs)} (within 30-50 target)")

    seen_ids: set[str] = set()
    groups: set[str] = set()
    scopes: set[str] = set()
    phone_re = re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)")
    email_re = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")

    for doc in all_docs:
        sid = doc["seedId"]
        assert_ok(sid not in seen_ids, f"Unique seedId: {sid}") if sid in seen_ids else None
        seen_ids.add(sid)
        groups.add(doc["skillGroup"])
        scopes.add(doc["visibilityScope"])
        body = f"{doc['title']}\n{doc['contentMd']}"
        assert_ok(not phone_re.search(body), f"No raw mobile phone PII in {sid}") if phone_re.search(body) else None
        assert_ok(not email_re.search(body), f"No raw email PII in {sid}") if email_re.search(body) else None

    assert_ok(len(seen_ids) == len(all_docs), f"All {len(all_docs)} seedIds are unique & free of raw PII")
    assert_ok(REQUIRED_SKILL_GROUPS.issubset(groups), f"All 4 skill groups covered: {sorted(groups)}")
    assert_ok(REQUIRED_ACL_SCOPES.issubset(scopes), f"All 3 ACL visibility scopes covered: {sorted(scopes)}")


def wait_for_containers_healthy(timeout_sec: int = 120) -> None:
    deadline = time.time() + timeout_sec
    while True:
        statuses: dict[str, str] = {}
        for name in EXPECTED_CONTAINERS:
            res = subprocess.run(
                ["docker", "inspect", "--format", "{{.State.Health.Status}}", name],
                capture_output=True,
                text=True,
                check=False,
            )
            statuses[name] = res.stdout.strip() if res.returncode == 0 else "missing"

        if all(st == "healthy" for st in statuses.values()):
            print(f"[PASS] All {len(EXPECTED_CONTAINERS)} ResolveFlow middleware containers are healthy")
            return

        if time.time() >= deadline:
            print(f"[FAIL] Middleware health timeout. Current statuses: {statuses}", file=sys.stderr)
            sys.exit(1)
        time.sleep(3)


def check_live_middleware() -> None:
    wait_for_containers_healthy(timeout_sec=120)

    # 1. Verify PostgreSQL dual databases: resolveflow & langfuse
    pg_res = subprocess.run(
        [
            "docker",
            "exec",
            "resolveflow-postgres-1",
            "psql",
            "-U",
            "resolveflow",
            "-d",
            "postgres",
            "-tAc",
            "SELECT datname FROM pg_database WHERE datname IN ('resolveflow','langfuse') ORDER BY datname;",
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    dbs = [line.strip() for line in pg_res.stdout.splitlines() if line.strip()]
    assert_ok(dbs == ["langfuse", "resolveflow"], f"PostgreSQL 16 dual databases ready: {dbs}")

    # 2. Verify Redis 8 native search + ReJSON modules
    env_text = (ROOT / "deploy" / "compose" / ".env").read_text(encoding="utf-8")
    redis_pwd = ""
    for line in env_text.splitlines():
        if line.startswith("REDIS_PASSWORD="):
            redis_pwd = line.split("=", 1)[1].strip()
    mod_res = subprocess.run(
        [
            "docker",
            "exec",
            "resolveflow-redis-1",
            "redis-cli",
            "-a",
            redis_pwd,
            "--no-auth-warning",
            "MODULE",
            "LIST",
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    modules_out = mod_res.stdout
    assert_ok("search" in modules_out and "ReJSON" in modules_out, "Redis 8 loaded RediSearch ('search') & RedisJSON ('ReJSON')")

    # 3. Verify Milvus HTTP healthz
    with urllib.request.urlopen("http://127.0.0.1:9091/healthz", timeout=5) as resp:
        body = resp.read().decode("utf-8").strip()
        assert_ok(resp.status == 200 and body == "OK", f"Milvus /healthz returned 200 {body}")

    # 4. Verify Langfuse v2 health endpoint
    with urllib.request.urlopen("http://127.0.0.1:3000/api/public/health", timeout=5) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
        assert_ok(resp.status == 200 and payload.get("status") == "OK", f"Langfuse v2 /api/public/health OK: {payload}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Verify ResolveFlow Phase 0 deliverables")
    parser.add_argument("--check-docker", action="store_true", help="Also verify live Docker middleware health")
    args = parser.parse_args()

    check_git_safety()
    check_openapi_contract()
    check_seed_corpus()
    if args.check_docker:
        check_live_middleware()

    print("\nALL PHASE 0 CHECKS PASSED!")


if __name__ == "__main__":
    main()
