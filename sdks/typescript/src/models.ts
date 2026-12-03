export type ExecutionStatus =
  | "RUNNING"
  | "WAITING_ASYNC"
  | "COMPLETED"
  | "FAILED"
  | "COMPENSATING"
  | "COMPENSATED"
  | "COMPENSATION_FAILED";

export type TenantStatus = "ACTIVE" | "SUSPENDED";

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

export interface KtorSecClientOptions {
  baseUrl: string;
  tenantId?: string;
  bearerToken?: string;
  timeoutMs?: number;
  fetchFn?: typeof fetch;
}

export interface StartExecutionOptions {
  idempotencyKey?: string;
  correlationId?: string;
  traceId?: string;
  tenantId?: string;
}

export interface ResumeExecutionOptions {
  idempotencyKey?: string;
  tenantId?: string;
}
