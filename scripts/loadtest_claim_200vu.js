import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

/**
 * ResolveFlow 200 并发抢同一张工单压测脚本（k6）。
 * 使用方式：
 *   k6 run -e BASE_URL=http://localhost:8080 -e TICKET_ID=1 -e AGENT_TOKEN=<jwt> scripts/loadtest_claim_200vu.js
 */
const claimSuccess = new Counter('claim_success_total');
const claimConflict = new Counter('claim_conflict_total');
const serverErrors = new Counter('claim_server_error_total');

export const options = {
  scenarios: {
    claim_burst: {
      executor: 'per-vu-iterations',
      vus: 200,
      iterations: 1,
      maxDuration: '30s',
    },
  },
  thresholds: {
    claim_success_total: ['count==1'],
    claim_conflict_total: ['count==199'],
    claim_server_error_total: ['count==0'],
  },
};

export default function () {
  const baseUrl = __ENV.BASE_URL || 'http://localhost:8080';
  const ticketId = __ENV.TICKET_ID;
  const token = __ENV.AGENT_TOKEN;

  const res = http.post(`${baseUrl}/api/v1/tickets/${ticketId}/claim`, null, {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
    },
  });

  if (res.status === 200) {
    claimSuccess.add(1);
  } else if (res.status === 409) {
    claimConflict.add(1);
  } else {
    serverErrors.add(1);
  }

  check(res, {
    'status is 200 or 409': (r) => r.status === 200 || r.status === 409,
  });
}
