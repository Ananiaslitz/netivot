export type ExecutionStatus =
  | "RUNNING"
  | "WAITING_ASYNC"
  | "COMPLETED"
  | "FAILED"
  | "COMPENSATING"
  | "COMPENSATED"
  | "COMPENSATION_FAILED";

export type TenantStatus = "ACTIVE" | "SUSPENDED";

export const TERMINAL_EXECUTION_STATUSES: ReadonlySet<ExecutionStatus> = new Set([
  "COMPLETED",
  "FAILED",
  "COMPENSATED",
  "COMPENSATION_FAILED",
]);

export interface RetryPolicy {
  maxAttempts: number;
  baseDelayMs?: number;
  maxDelayMs?: number;
}

export interface ExecutionSnapshot {
  execution_id: string;
  workflow_name: string;
  workflow_version: string;
  idempotency_key: string;
  correlation_id: string;
  current_state: string;
  status: ExecutionStatus;
  context_data: Record<string, unknown>;
  timeout_at?: string | null;
  trace_id?: string | null;
  tenant_id: string;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface ExecutionEvent {
  id: string;
  sequence_num: number;
  state_name: string;
  event_type: string;
  payload: Record<string, unknown>;
  created_at: string;
}

export interface ExecutionDetails {
  execution: ExecutionSnapshot;
  events: ExecutionEvent[];
}

export interface WorkflowSummary {
  name: string;
  version: string;
  initial_state: string;
  checksum_sha256: string;
  states: Array<Record<string, unknown>>;
}

export interface Tenant {
  id: string;
  name: string;
  status: TenantStatus;
  metadata: Record<string, unknown>;
  created_at: string;
  updated_at: string;
}

export interface NetivotClientOptions {
  baseUrl: string;
  tenantId?: string;
  bearerToken?: string;
  timeoutMs?: number;
  retryPolicy?: RetryPolicy;
  fetchFn?: typeof fetch;
}

export interface RequestOptions {
  traceId?: string;
  traceparent?: string;
  tenantId?: string;
  signal?: AbortSignal;
}

export interface StartExecutionOptions extends RequestOptions {
  idempotencyKey?: string;
  correlationId?: string;
}

export interface ResumeExecutionOptions extends RequestOptions {
  idempotencyKey?: string;
}
