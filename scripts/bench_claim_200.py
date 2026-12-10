"""Live 200-concurrency single-ticket claim stress test against Java 21 backend + PG 16 + Redis 8."""

from __future__ import annotations

import asyncio
import json
import math
import time
from pathlib import Path
from typing import Any

import httpx

BASE_URL = "http://127.0.0.1:8080"
CONCURRENCY = 200
ROUNDS = 3
OUT_PATH = Path(__file__).resolve().parent / "claim_200_results.json"


def _percentile(sorted_vals: list[float], pct: float) -> float:
    if not sorted_vals:
        return 0.0
    idx = min(len(sorted_vals) - 1, max(0, math.ceil((pct / 100.0) * len(sorted_vals)) - 1))
    return round(sorted_vals[idx], 2)


async def _login(client: httpx.AsyncClient, username: str) -> str:
    resp = await client.post(
        f"{BASE_URL}/api/v1/auth/login",
        json={"tenantCode": "acme", "username": username, "password": "Pass1234!"},
    )
    resp.raise_for_status()
    return str(resp.json()["data"]["accessToken"])


async def _create_pending_ticket(client: httpx.AsyncClient, customer_token: str, round_idx: int) -> int:
    resp = await client.post(
        f"{BASE_URL}/api/v1/tickets",
        headers={"Authorization": f"Bearer {customer_token}"},
        json={
            "title": f"压测工单 Round-{round_idx}: 200 并发抢单一致性验证",
            "description": "验证 Redis 辅助锁 + PostgreSQL 乐观锁在 200 并发瞬时脉冲下仅 1 人成功、零 500。",
            "priority": "P1",
        },
    )
    resp.raise_for_status()
    ticket_id = int(resp.json()["data"]["id"])

    # Wait until async triage consumer moves ticket into PENDING_CLAIM
    for _ in range(40):
        detail = await client.get(
            f"{BASE_URL}/api/v1/tickets/{ticket_id}",
            headers={"Authorization": f"Bearer {customer_token}"},
        )
        detail.raise_for_status()
        if detail.json()["data"]["status"] == "PENDING_CLAIM":
            return ticket_id
        await asyncio.sleep(0.15)
    raise RuntimeError(f"Ticket {ticket_id} did not reach PENDING_CLAIM in time")


async def run_stress_test() -> dict[str, Any]:
    limits = httpx.Limits(max_connections=250, max_keepalive_connections=250)
    timeout = httpx.Timeout(30.0)
    async with httpx.AsyncClient(limits=limits, timeout=timeout) as client:
        customer_token = await _login(client, "customer")
        staff_tokens = [
            await _login(client, "l1_pay"),
            await _login(client, "l1_auth"),
            await _login(client, "l2_expert"),
            await _login(client, "admin"),
        ]

        # Warmup one request so Tomcat & HikariCP pools are initialized
        await client.get(
            f"{BASE_URL}/api/v1/tickets?pageNum=1&pageSize=1",
            headers={"Authorization": f"Bearer {staff_tokens[0]}"},
        )

        round_reports: list[dict[str, Any]] = []
        all_latencies: list[float] = []
        total_200 = 0
        total_409 = 0
        total_5xx = 0
        total_other = 0

        for r in range(1, ROUNDS + 1):
            ticket_id = await _create_pending_ticket(client, customer_token, r)
            start_gate = asyncio.Event()

            async def worker(idx: int, tid: int = ticket_id) -> tuple[int, float]:
                token = staff_tokens[idx % len(staff_tokens)]
                await start_gate.wait()
                t0 = time.perf_counter()
                resp = await client.post(
                    f"{BASE_URL}/api/v1/tickets/{tid}/claim",
                    headers={"Authorization": f"Bearer {token}"},
                )
                return resp.status_code, (time.perf_counter() - t0) * 1000.0

            tasks = [asyncio.create_task(worker(i)) for i in range(CONCURRENCY)]
            await asyncio.sleep(0.05)
            wall_t0 = time.perf_counter()
            start_gate.set()
            outcomes = await asyncio.gather(*tasks)
            wall_sec = time.perf_counter() - wall_t0

            s200 = sum(1 for code, _ in outcomes if code == 200)
            s409 = sum(1 for code, _ in outcomes if code == 409)
            s5xx = sum(1 for code, _ in outcomes if code >= 500)
            sother = len(outcomes) - s200 - s409 - s5xx
            lats = sorted(lat for _, lat in outcomes)

            total_200 += s200
            total_409 += s409
            total_5xx += s5xx
            total_other += sother
            all_latencies.extend(lats)

            # Verify final DB state via API
            final_detail = await client.get(
                f"{BASE_URL}/api/v1/tickets/{ticket_id}",
                headers={"Authorization": f"Bearer {staff_tokens[2]}"},
            )
            final_data = final_detail.json()["data"]

            round_reports.append(
                {
                    "round": r,
                    "ticketId": ticket_id,
                    "concurrency": CONCURRENCY,
                    "wallTimeSeconds": round(wall_sec, 3),
                    "qps": round(CONCURRENCY / max(wall_sec, 0.001), 1),
                    "http200Count": s200,
                    "http409Count": s409,
                    "http5xxCount": s5xx,
                    "otherCount": sother,
                    "p50Ms": _percentile(lats, 50),
                    "p95Ms": _percentile(lats, 95),
                    "p99Ms": _percentile(lats, 99),
                    "maxMs": _percentile(lats, 100),
                    "finalStatus": final_data["status"],
                    "finalVersion": final_data["version"],
                    "finalAssigneeId": final_data["assigneeId"],
                }
            )
            assert s200 == 1, f"Expected exactly 1 winner, got {s200}"
            assert s5xx == 0, f"Expected zero 5xx errors, got {s5xx}"

        all_latencies.sort()
        summary = {
            "target": f"{BASE_URL}/api/v1/tickets/{{id}}/claim",
            "concurrencyPerRound": CONCURRENCY,
            "rounds": ROUNDS,
            "totalRequests": CONCURRENCY * ROUNDS,
            "totalWinnersHttp200": total_200,
            "totalConflictsHttp409": total_409,
            "totalServerErrorsHttp5xx": total_5xx,
            "totalOther": total_other,
            "avgQps": round(
                sum(r["qps"] for r in round_reports) / len(round_reports), 1
            ),
            "overallP50Ms": _percentile(all_latencies, 50),
            "overallP95Ms": _percentile(all_latencies, 95),
            "overallP99Ms": _percentile(all_latencies, 99),
            "overallMaxMs": _percentile(all_latencies, 100),
            "roundsDetail": round_reports,
        }
        OUT_PATH.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(summary, ensure_ascii=False, indent=2))
        return summary


if __name__ == "__main__":
    asyncio.run(run_stress_test())
