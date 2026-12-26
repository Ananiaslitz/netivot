---
title: 5-Minute Quickstart
sidebar_position: 2
---

# 5-Minute Quickstart

Go from `git clone` to a running Saga with async callbacks, LIFO compensation, and full observability in under 5 minutes.

## 1. Start the Local Stack

```bash
docker compose up -d --build
```

Verify readiness:

```bash
curl -sf http://localhost:8080/health/ready
```

## 2. Trigger & Resume a Saga

Start the bundled `pix-cashout` workflow. It executes `VALIDATE_ACCOUNT` -> `HOLD_FUNDS` and pauses at `DISPATCH_SPI` with `202 Accepted`:

```bash
curl -s -X POST http://localhost:8080/v1/workflows/pix-cashout/executions \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: idem-demo-001" \
  -H "X-Correlation-Id: corr-demo-001" \
  -d '{"amount": 250.0, "pix_key": "user@example.com"}'
```

Resume the async callback to settle and complete (`200 OK`):

```bash
curl -s -X POST http://localhost:8080/v1/workflows/resume/corr-demo-001 \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: idem-resume-001" \
  -d '{"event": "SPI_CONFIRMED", "data": {"end_to_end_id": "E2E-001"}}'
```

## 3. Explore the Control Plane

- **CNCF Admin Console (Air-Gap Safe):** `http://localhost:8080/admin`
- **Swagger UI (OpenAPI 3.1):** `http://localhost:8080/docs`
- **AsyncAPI Docs:** `http://localhost:8080/asyncapi`
- **Grafana Dashboard:** `http://localhost:3000/d/netivot-overview/netivot-saga-execution-coordinator`
- **Prometheus UI:** `http://localhost:9090`
