import {
  ExecutionDetails,
  ExecutionSnapshot,
  NetivotClientOptions,
  RequestOptions,
  ResumeExecutionOptions,
  RetryPolicy,
  StartExecutionOptions,
  TERMINAL_EXECUTION_STATUSES,
  Tenant,
  TenantStatus,
  WorkflowSummary,
} from "./models.js";

export class NetivotApiError extends Error {
  constructor(
    public readonly statusCode: number,
    public readonly errorCode: string,
    message: string
  ) {
    super(`[${statusCode}] ${errorCode}: ${message}`);
    this.name = "NetivotApiError";
  }

  isConflict(): boolean {
    return this.statusCode === 409;
  }

  isRetryable(): boolean {
    return (
      this.statusCode === 429 ||
      this.statusCode === 502 ||
      this.statusCode === 503 ||
      this.statusCode === 504 ||
      (this.statusCode === 409 && this.errorCode === "OPTIMISTIC_LOCK_CONFLICT")
    );
  }
}

export class NetivotClient {
  private readonly baseUrl: string;
  private readonly tenantId: string;
  private readonly bearerToken?: string;
  private readonly timeoutMs: number;
  private readonly retryPolicy: Required<RetryPolicy>;
  private readonly fetchFn: typeof fetch;

  constructor(options: NetivotClientOptions) {
    this.baseUrl = requireNonBlank(options.baseUrl, "baseUrl").replace(/\/+$/, "");
    this.tenantId = nonBlankOrDefault(options.tenantId, "default");
    this.bearerToken = options.bearerToken;
    this.timeoutMs = options.timeoutMs ?? 15_000;
    this.retryPolicy = {
      maxAttempts: Math.max(1, options.retryPolicy?.maxAttempts ?? 1),
      baseDelayMs: options.retryPolicy?.baseDelayMs ?? 100,
      maxDelayMs: options.retryPolicy?.maxDelayMs ?? 2_000,
    };
    this.fetchFn = options.fetchFn ?? fetch;
  }

  async startExecution(
    workflowName: string,
    payload: Record<string, unknown>,
    options: StartExecutionOptions = {}
  ): Promise<ExecutionSnapshot> {
    const safeWorkflow = encodeURIComponent(requireNonBlank(workflowName, "workflowName"));
    const headers: Record<string, string> = {
      "Idempotency-Key": nonBlankOrDefault(options.idempotencyKey, crypto.randomUUID()),
      "X-Correlation-Id": nonBlankOrDefault(options.correlationId, crypto.randomUUID()),
      "X-Tenant-Id": nonBlankOrDefault(options.tenantId, this.tenantId),
    };
    if (options.traceId?.trim()) headers["X-Trace-Id"] = options.traceId;
    if (options.traceparent?.trim()) headers["traceparent"] = options.traceparent;

    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/workflows/${safeWorkflow}/executions`,
      payload,
      headers,
      options.signal
    );
  }

  async resumeExecution(
    correlationId: string,
    event: string,
    data: Record<string, unknown> = {},
    options: ResumeExecutionOptions = {}
  ): Promise<ExecutionSnapshot> {
    const safeCorr = encodeURIComponent(requireNonBlank(correlationId, "correlationId"));
    const safeEvent = requireNonBlank(event, "event");
    const headers: Record<string, string> = {
      "Idempotency-Key": nonBlankOrDefault(options.idempotencyKey, crypto.randomUUID()),
      "X-Tenant-Id": nonBlankOrDefault(options.tenantId, this.tenantId),
    };
    if (options.traceId?.trim()) headers["X-Trace-Id"] = options.traceId;
    if (options.traceparent?.trim()) headers["traceparent"] = options.traceparent;

    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/workflows/resume/${safeCorr}`,
      { event: safeEvent, data },
      headers,
      options.signal
    );
  }

  async getExecution(executionId: string, options: RequestOptions = {}): Promise<ExecutionDetails> {
    const safeId = encodeURIComponent(requireNonBlank(executionId, "executionId"));
    const headers: Record<string, string> = {
      "X-Tenant-Id": nonBlankOrDefault(options.tenantId, this.tenantId),
    };
    if (options.traceId?.trim()) headers["X-Trace-Id"] = options.traceId;
    if (options.traceparent?.trim()) headers["traceparent"] = options.traceparent;

    return this.requestJson<ExecutionDetails>(
      "GET",
      `/v1/executions/${safeId}`,
      undefined,
      headers,
      options.signal
    );
  }

  async waitForCompletion(
    executionId: string,
    timeoutMs = 30_000,
    options: RequestOptions = {}
  ): Promise<ExecutionDetails> {
    const deadline = Date.now() + timeoutMs;
    let interval = 100;
    while (true) {
      const details = await this.getExecution(executionId, options);
      if (TERMINAL_EXECUTION_STATUSES.has(details.execution.status)) {
        return details;
      }
      const remaining = deadline - Date.now();
      if (remaining <= 0) {
        throw new NetivotApiError(
          408,
          "POLL_TIMEOUT",
          `Execution '${executionId}' did not complete within ${timeoutMs}ms`
        );
      }
      const jitter = Math.floor(Math.random() * Math.max(1, interval / 2));
      await sleep(Math.min(remaining, interval + jitter), options.signal);
      interval = Math.min(1_000, interval * 2);
    }
  }

  async listWorkflows(options: RequestOptions = {}): Promise<WorkflowSummary[]> {
    return this.requestJson<WorkflowSummary[]>("GET", "/v1/workflows", undefined, {}, options.signal);
  }

  async forceCompensate(
    executionId: string,
    reason = "Manual compensation",
    options: RequestOptions = {}
  ): Promise<ExecutionSnapshot> {
    const safeId = encodeURIComponent(requireNonBlank(executionId, "executionId"));
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/admin/executions/${safeId}/compensate`,
      { reason },
      { "Idempotency-Key": crypto.randomUUID() },
      options.signal
    );
  }

  async retryExecution(executionId: string, options: RequestOptions = {}): Promise<ExecutionSnapshot> {
    const safeId = encodeURIComponent(requireNonBlank(executionId, "executionId"));
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/admin/executions/${safeId}/retry`,
      undefined,
      { "Idempotency-Key": crypto.randomUUID() },
      options.signal
    );
  }

  async listTenants(options: RequestOptions = {}): Promise<Tenant[]> {
    return this.requestJson<Tenant[]>("GET", "/v1/admin/tenants", undefined, {}, options.signal);
  }

  async createTenant(
    id: string,
    name: string,
    metadata: Record<string, unknown> = {},
    options: RequestOptions = {}
  ): Promise<Tenant> {
    requireNonBlank(id, "id");
    requireNonBlank(name, "name");
    return this.requestJson<Tenant>(
      "POST",
      "/v1/admin/tenants",
      { id, name, metadata },
      {},
      options.signal
    );
  }

  async updateTenantStatus(
    tenantId: string,
    status: TenantStatus,
    options: RequestOptions = {}
  ): Promise<Tenant> {
    const safeTenant = encodeURIComponent(requireNonBlank(tenantId, "tenantId"));
    return this.requestJson<Tenant>(
      "PATCH",
      `/v1/admin/tenants/${safeTenant}/status`,
      { status },
      {},
      options.signal
    );
  }

  async pollTask(
    queueName: string,
    workerId: string,
    leaseMs = 30000,
    options: RequestOptions = {}
  ): Promise<Record<string, unknown>> {
    const tenant = options.tenantId?.trim() || this.tenantId;
    return this.requestJson<Record<string, unknown>>(
      "POST",
      "/v1/tasks/poll",
      { queue_name: queueName, worker_id: workerId, lease_ms: leaseMs },
      { "X-Tenant-Id": tenant },
      options.signal
    );
  }

  async completeTask(
    taskId: string,
    taskToken: string,
    result: Record<string, unknown> = {},
    options: RequestOptions = {}
  ): Promise<ExecutionSnapshot> {
    const tenant = options.tenantId?.trim() || this.tenantId;
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/tasks/${encodeURIComponent(taskId)}/complete`,
      { task_token: taskToken, result },
      { "X-Tenant-Id": tenant },
      options.signal
    );
  }

  async sendSignal(
    correlationId: string,
    signalName: string,
    payload: Record<string, unknown> = {},
    options: RequestOptions = {}
  ): Promise<Record<string, unknown>> {
    const tenant = options.tenantId?.trim() || this.tenantId;
    return this.requestJson<Record<string, unknown>>(
      "POST",
      `/v1/workflows/signals/${encodeURIComponent(correlationId)}/${encodeURIComponent(signalName)}`,
      payload,
      { "X-Tenant-Id": tenant },
      options.signal
    );
  }

  async listHumanTasks(options: RequestOptions = {}): Promise<Record<string, unknown>[]> {
    const tenant = options.tenantId?.trim() || this.tenantId;
    return this.requestJson<Record<string, unknown>[]>(
      "GET",
      "/v1/human-tasks",
      undefined,
      { "X-Tenant-Id": tenant },
      options.signal
    );
  }

  async completeHumanTask(
    taskId: string,
    approved: boolean,
    formData: Record<string, unknown> = {},
    options: RequestOptions = {}
  ): Promise<ExecutionSnapshot> {
    const tenant = options.tenantId?.trim() || this.tenantId;
    return this.requestJson<ExecutionSnapshot>(
      "POST",
      `/v1/human-tasks/${encodeURIComponent(taskId)}/complete`,
      { approved, form_data: formData },
      { "X-Tenant-Id": tenant },
      options.signal
    );
  }

  private async requestJson<T>(
    method: string,
    path: string,
    body?: unknown,
    extraHeaders: Record<string, string> = {},
    callerSignal?: AbortSignal
  ): Promise<T> {
    const headers: Record<string, string> = { ...extraHeaders };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (this.bearerToken) headers["Authorization"] = `Bearer ${this.bearerToken}`;
    const serializedBody = body !== undefined ? JSON.stringify(body) : undefined;

    for (let attempt = 1; ; attempt++) {
      const timeoutSignal = AbortSignal.timeout(this.timeoutMs);
      const signal = callerSignal ? AbortSignal.any([callerSignal, timeoutSignal]) : timeoutSignal;

      try {
        const resp = await this.fetchFn(`${this.baseUrl}${path}`, {
          method,
          headers,
          body: serializedBody,
          signal,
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
            // non-JSON error body
          }
          const err = new NetivotApiError(resp.status, code, msg);
          if (attempt >= this.retryPolicy.maxAttempts || !err.isRetryable()) {
            throw err;
          }
        } else {
          if (!text) {
            throw new NetivotApiError(resp.status, "EMPTY_RESPONSE", "Expected JSON response body");
          }
          return JSON.parse(text) as T;
        }
      } catch (err) {
        if (err instanceof NetivotApiError) {
          if (attempt >= this.retryPolicy.maxAttempts || !err.isRetryable()) throw err;
        } else if (callerSignal?.aborted || attempt >= this.retryPolicy.maxAttempts) {
          throw err;
        }
      }

      const exp = Math.min(
        this.retryPolicy.maxDelayMs,
        this.retryPolicy.baseDelayMs * Math.pow(2, Math.min(attempt - 1, 10))
      );
      const sleepMs = exp > 0 ? Math.floor(Math.random() * (exp + 1)) : 0;
      if (sleepMs > 0) await sleep(sleepMs, callerSignal);
    }
  }
}

function requireNonBlank(value: string, field: string): string {
  if (!value || !value.trim()) {
    throw new Error(`${field} must not be blank`);
  }
  return value;
}

function nonBlankOrDefault(value: string | undefined, fallback: string): string {
  return value && value.trim() ? value : fallback;
}

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(signal.reason);
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(signal?.reason);
    };
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}
