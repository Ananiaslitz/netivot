import { describe, it } from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { KtorSecApiError, KtorSecClient } from "../src/index.js";

describe("KtorSecClient (TypeScript SDK)", () => {
  it("sends headers, decodes start/resume, and throws typed KtorSecApiError", async () => {
    const server = http.createServer((req, res) => {
      assert.equal(req.headers["authorization"], "Bearer jwt-ts");
      res.setHeader("Content-Type", "application/json");

      if (req.method === "POST" && req.url === "/v1/workflows/pix-cashout/executions") {
        assert.equal(req.headers["x-tenant-id"], "bank-a");
        assert.ok(req.headers["idempotency-key"]);
        assert.equal(req.headers["x-correlation-id"], "corr-ts-1");
        res.statusCode = 202;
        res.end(
          JSON.stringify({
            execution_id: "01a285e8-9c4b-7000-b064-1b086ae55afd",
            workflow_name: "pix-cashout",
            workflow_version: "1.0.0",
            idempotency_key: "idem-1",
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
    });

    try {
      const snap = await client.startExecution("pix-cashout", { amount: 150 }, { correlationId: "corr-ts-1" });
      assert.equal(snap.status, "WAITING_ASYNC");
      assert.equal(snap.tenant_id, "bank-a");

      await assert.rejects(
        () => client.createTenant("bank-a", "Bank A"),
        (err: unknown) =>
          err instanceof KtorSecApiError &&
          err.statusCode === 409 &&
          err.errorCode === "TENANT_ALREADY_EXISTS"
      );
    } finally {
      server.close();
    }
  });
});
