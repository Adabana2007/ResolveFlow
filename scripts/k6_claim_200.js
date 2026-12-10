import http from 'k6/http'
import { check } from 'k6'
import { Counter } from 'k6/metrics'

// Usage:
//   k6 run -e BASE_URL=http://127.0.0.1:8080 -e TOKEN=<JWT> -e TICKET_ID=<ID> scripts/k6_claim_200.js
export const options = {
  scenarios: {
    claim_burst_200: {
      executor: 'per-vu-iterations',
      vus: 200,
      iterations: 1,
      maxDuration: '30s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<1'],
    claim_success_count: ['count==1'],
    claim_5xx_count: ['count==0'],
  },
}

const claimSuccess = new Counter('claim_success_count')
const claimConflict = new Counter('claim_conflict_count')
const claim5xx = new Counter('claim_5xx_count')

export default function () {
  const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:8080'
  const token = __ENV.TOKEN
  const ticketId = __ENV.TICKET_ID

  const res = http.post(`${baseUrl}/api/v1/tickets/${ticketId}/claim`, null, {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
    },
  })

  if (res.status === 200) {
    claimSuccess.add(1)
  } else if (res.status === 409) {
    claimConflict.add(1)
  } else if (res.status >= 500) {
    claim5xx.add(1)
  }

  check(res, {
    'status is 200 or 409 (no 5xx)': (r) => r.status === 200 || r.status === 409,
  })
}
