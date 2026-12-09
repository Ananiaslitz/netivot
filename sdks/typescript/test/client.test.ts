import { describe, it } from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { KtorSecApiError, KtorSecClient } from "../src/index.js";

describe("KtorSecClient (TypeScript SDK)", () => {
  it("retries 503 with same Idempotency-Key, propagates traceparent, and throws typed errors", async () => {
    const seenKeys: string[] = [];
    let attempts = 0;

    const server = http.createServer((req, res) => {
      assert.equal(req.headers["authorization"], "Bearer jwt-ts");
      res.setHeader("Content-Type", "application/json");

      if (req.method === "POST" && req.url === "/v1/workflows/pix-cashout/executions") {
        seenKeys.push(String(req.headers["idempotency-key"] ?? ""));
        assert.equal(req.headers["x-tenant-id"], "bank-a");
        assert.equal(req.headers["traceparent"], "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        attempts++;
        if (attempts === 1) {
          res.statusCode = 503;
          res.end(JSON.stringify({ error: "UNAVAILABLE", message: "busy" }));
          return;
        }
        res.statusCode = 202;
        res.end(
          JSON.stringify({
            execution_id: "01a285e8-9c4b-7000-b064-1b086ae55afd",
            workflow_name: "pix-cashout",
            workflow_version: "1.0.0",
            idempotency_key: req.headers["idempotency-key"],
            correlation_id: "corr-ts-1",
            current_state: "DISPATCH_SPI",
            status: "WAITING_ASYNC",
            context_data: {},
            tenant_id: "bank-a",
            version: 2,
            created_at: "2026-12-17T12:00:00Z",
            updated_at: "2026-12-17T12:00:00Z",
          })
        );
        return;
      }

      if (req.method === "POST" && req.url === "/v1/admin/tenants") {
        res.statusCode = 409;
        res.end(JSON.stringify({ error: "TENANT_ALREADY_EXISTS", message: "Already exists" }));
        return;
      }

      res.statusCode = 404;
      res.end(JSON.stringify({ error: "NOT_FOUND", message: "Not found" }));
    });

    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as { port: number };
    const client = new KtorSecClient({
      baseUrl: `http://127.0.0.1:${addr.port}`,
      tenantId: "bank-a",
      bearerToken: "jwt-ts",
      retryPolicy: { maxAttempts: 3, baseDelayMs: 1, maxDelayMs: 5 },
    });

    try {
      const snap = await client.startExecution(
        "pix-cashout",
        { amount: 150 },
        {
          correlationId: "corr-ts-1",
          idempotencyKey: "   ",
          traceparent: "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
        }
      );
      assert.equal(snap.status, "WAITING_ASYNC");
      assert.equal(seenKeys.length, 2);
      assert.equal(seenKeys[0], seenKeys[1]);
      assert.ok(seenKeys[0].length > 10);

      await assert.rejects(
        () => client.createTenant("bank-a", "Bank A"),
        (err: unknown) =>
          err instanceof KtorSecApiError &&
          err.statusCode === 409 &&
          err.errorCode === "TENANT_ALREADY_EXISTS" &&
          err.isConflict() &&
          !err.isRetryable()
      );
    } finally {
      server.close();
    }
  });
});
