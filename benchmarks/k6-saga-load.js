import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  stages: [
    { duration: '15s', target: 10 },
    { duration: '30s', target: 30 },
    { duration: '15s', target: 0 },
  ],
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<250', 'p(99)<600'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const TENANT_ID = __ENV.TENANT_ID || 'default';
const BEARER_TOKEN = __ENV.BEARER_TOKEN || '';

function headers(extra = {}) {
  const h = Object.assign(
    {
      'Content-Type': 'application/json',
      'X-Tenant-Id': TENANT_ID,
    },
    extra
  );
  if (BEARER_TOKEN) {
    h['Authorization'] = `Bearer ${BEARER_TOKEN}`;
  }
  return h;
}

export default function () {
  const uid = `${__VU}-${__ITER}-${Date.now()}`;
  const corrId = `corr-bench-${uid}`;

  // 1. Start Saga (pauses at DISPATCH_SPI -> 202 Accepted)
  const startRes = http.post(
    `${BASE_URL}/v1/workflows/pix-cashout/executions`,
    JSON.stringify({ amount: 125.5, pix_key: 'bench@netivot.dev' }),
    {
      headers: headers({
        'Idempotency-Key': `idem-start-${uid}`,
        'X-Correlation-Id': corrId,
      }),
    }
  );

  check(startRes, {
    'start status is 202': (r) => r.status === 202,
  });

  if (startRes.status !== 202) {
    sleep(0.1);
    return;
  }

  const started = startRes.json();
  const execId = started.execution_id;

  // 2. Resume Async Callback (-> 200 OK COMPLETED)
  const resumeRes = http.post(
    `${BASE_URL}/v1/workflows/resume/${corrId}`,
    JSON.stringify({
      event: 'SPI_CONFIRMED',
      data: { end_to_end_id: `E2E-${uid}` },
    }),
    {
      headers: headers({
        'Idempotency-Key': `idem-resume-${uid}`,
      }),
    }
  );

  check(resumeRes, {
    'resume status is 200': (r) => r.status === 200,
    'execution completed': (r) => r.json('status') === 'COMPLETED',
  });

  // 3. Query Execution Trail
  const getRes = http.get(`${BASE_URL}/v1/executions/${execId}`, {
    headers: headers(),
  });

  check(getRes, {
    'get status is 200': (r) => r.status === 200,
  });
}
