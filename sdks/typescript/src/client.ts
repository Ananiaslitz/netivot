import {
  ExecutionDetails,
  ExecutionSnapshot,
  KtorSecClientOptions,
  ResumeExecutionOptions,
  StartExecutionOptions,
  Tenant,
  TenantStatus,
  WorkflowSummary,
} from "./models.js";

export class KtorSecApiError extends Error {
  constructor(
    public readonly statusCode: number,
    public readonly errorCode: string,
    message: string
  ) {
    super(`[${statusCode}] ${errorCode}: ${message}`);
    this.name = "KtorSecApiError";
  }
}

export class KtorSecClient {
  private readonly baseUrl: string;
  private readonly tenantId: string;
  private readonly bearerToken?: string;
  private readonly timeoutMs: number;
  private readonly fetchFn: typeof fetch;

  constructor(options: KtorSecClientOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, "");
    this.tenantId = options.tenantId ?? "default";
    this.bearerToken = options.bearerToken;
    this.timeoutMs = options.timeoutMs ?? 15_000;
    this.fetchFn = options.fetchFn ?? fetch;
  }

  async startExecution(
    workflowName: string,
    payload: Record<string, unknown>,
    options: StartExecutionOptions = {}
  ): Promise<ExecutionSnapshot> {
    const headers: Record<string, string> = {
      "Idempotency-Key": options.idempotencyKey ?? crypto.randomUUID(),
      "X-Correlation-Id": options.correlationId ?? crypto.randomUUID(),
      "X-Tenant-Id": options.tenantId ?? this.tenantId,
    };
    if (options.traceId) headers["X-Trace-Id"] = options.traceId;
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/workflows/${encodeURIComponent(workflowName)}/executions`,
      payload,
      headers
    );
  }

  async resumeExecution(
    correlationId: string,
    event: string,
    data: Record<string, unknown> = {},
    options: ResumeExecutionOptions = {}
  ): Promise<ExecutionSnapshot> {
    const headers: Record<string, string> = {
      "Idempotency-Key": options.idempotencyKey ?? crypto.randomUUID(),
      "X-Tenant-Id": options.tenantId ?? this.tenantId,
    };
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/workflows/resume/${encodeURIComponent(correlationId)}`,
      { event, data },
      headers
    );
  }

  async getExecution(executionId: string): Promise<ExecutionDetails> {
    return this.requestJson<ExecutionDetails>(
      "GET",
      `/v1/executions/${encodeURIComponent(executionId)}`,
      undefined,
      { "X-Tenant-Id": this.tenantId }
    );
  }

  async listWorkflows(): Promise<WorkflowSummary[]> {
    return this.requestJson<WorkflowSummary[]>("GET", "/v1/workflows");
  }

  async forceCompensate(
    executionId: string,
    reason = "Manual compensation"
  ): Promise<ExecutionSnapshot> {
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/admin/executions/${encodeURIComponent(executionId)}/compensate`,
      { reason }
    );
  }

  async retryExecution(executionId: string): Promise<ExecutionSnapshot> {
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/admin/executions/${encodeURIComponent(executionId)}/retry`
    );
  }

  async listTenants(): Promise<Tenant[]> {
    return this.requestJson<Tenant[]>("GET", "/v1/admin/tenants");
  }

  async createTenant(
    id: string,
    name: string,
    metadata: Record<string, unknown> = {}
  ): Promise<Tenant> {
    return this.requestJson<Tenant>("POST", "/v1/admin/tenants", {
      id,
      name,
      metadata,
    });
  }

  async updateTenantStatus(tenantId: string, status: TenantStatus): Promise<Tenant> {
    return this.requestJson<Tenant>(
      "PATCH",
      `/v1/admin/tenants/${encodeURIComponent(tenantId)}/status`,
      { status }
    );
  }

  private async requestJson<T>(
    method: string,
    path: string,
    body?: unknown,
    extraHeaders: Record<string, string> = {}
  ): Promise<T> {
    const headers: Record<string, string> = { ...extraHeaders };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (this.bearerToken) headers["Authorization"] = `Bearer ${this.bearerToken}`;

    const resp = await this.fetchFn(`${this.baseUrl}${path}`, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal: AbortSignal.timeout(this.timeoutMs),
    });

    const text = await resp.text();
    if (!resp.ok) {
      let code = `HTTP_${resp.status}`;
      let msg = text || resp.statusText;
      try {
        const parsed = JSON.parse(text) as { error?: string; message?: string };
        if (parsed.error) code = parsed.error;
        if (parsed.message) msg = parsed.message;
      } catch {
        // ignore non-JSON error body
      }
      throw new KtorSecApiError(resp.status, code, msg);
    }
    return (text ? JSON.parse(text) : undefined) as T;
  }
}
