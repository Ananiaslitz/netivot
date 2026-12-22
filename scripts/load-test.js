import http from "k6/http";
import { check, sleep } from "k6";

export const options = {
  scenarios: {
    saga_throughput: {
      executor: "ramping-vus",
      startVUs: 2,
      stages: [
        { duration: "15s", target: 20 },
        { duration: "30s", target: 20 },
        { duration: "10s", target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ["rate<0.01"],
    http_req_duration: ["p(99)<500"],
  },
};

const BASE_URL = __ENV.NETIVOT_BASE_URL || "http://localhost:8080";

export default function () {
  const uid = `${__VU}-${__ITER}-${Date.now()}`;
  const corrId = `k6-corr-${uid}`;

  const startRes = http.post(
    `${BASE_URL}/v1/workflows/pix-cashout/executions`,
    JSON.stringify({
      account_id: "acc-load-1",
      amount: 42.5,
      pix_key: "k6@netivot.io",
    }),
    {
      headers: {
        "Content-Type": "application/json",
        "Idempotency-Key": `k6-idem-${uid}`,
        "X-Correlation-Id": corrId,
      },
    }
  );

  check(startRes, {
    "start returns 202": (r) => r.status === 202,
  });

  const resumeRes = http.post(
    `${BASE_URL}/v1/workflows/resume/${corrId}`,
    JSON.stringify({
      event: "SPI_CONFIRMED",
      data: { end_to_end_id: `E2E-${uid}` },
    }),
    {
      headers: {
        "Content-Type": "application/json",
      },
    }
  );

  check(resumeRes, {
    "resume returns 200": (r) => r.status === 200,
  });

  sleep(0.05);
}
