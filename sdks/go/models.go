package netivot

type ExecutionStatus string

const (
	StatusRunning            ExecutionStatus = "RUNNING"
	StatusWaitingAsync       ExecutionStatus = "WAITING_ASYNC"
	StatusCompleted          ExecutionStatus = "COMPLETED"
	StatusFailed             ExecutionStatus = "FAILED"
	StatusCompensating       ExecutionStatus = "COMPENSATING"
	StatusCompensated        ExecutionStatus = "COMPENSATED"
	StatusCompensationFailed ExecutionStatus = "COMPENSATION_FAILED"
)

func (s ExecutionStatus) IsTerminal() bool {
	switch s {
	case StatusCompleted, StatusFailed, StatusCompensated, StatusCompensationFailed:
		return true
	default:
		return false
	}
}

type TenantStatus string

const (
	TenantStatusActive    TenantStatus = "ACTIVE"
	TenantStatusSuspended TenantStatus = "SUSPENDED"
)

type RetryPolicy struct {
	MaxAttempts int
	BaseDelayMs int64
	MaxDelayMs  int64
}

type ExecutionSnapshot struct {
	ExecutionID     string          `json:"execution_id"`
	WorkflowName    string          `json:"workflow_name"`
	WorkflowVersion string          `json:"workflow_version"`
	IdempotencyKey  string          `json:"idempotency_key"`
	CorrelationID   string          `json:"correlation_id"`
	CurrentState    string          `json:"current_state"`
	Status          ExecutionStatus `json:"status"`
	ContextData     map[string]any  `json:"context_data"`
	TimeoutAt       *string         `json:"timeout_at,omitempty"`
	TraceID         *string         `json:"trace_id,omitempty"`
	TenantID        string          `json:"tenant_id"`
	Version         int64           `json:"version"`
	CreatedAt       string          `json:"created_at"`
	UpdatedAt       string          `json:"updated_at"`
}

type ExecutionEvent struct {
	ID          string         `json:"id"`
	SequenceNum int            `json:"sequence_num"`
	StateName   string         `json:"state_name"`
	EventType   string         `json:"event_type"`
	Payload     map[string]any `json:"payload"`
	CreatedAt   string         `json:"created_at"`
}

type ExecutionDetails struct {
	Execution ExecutionSnapshot `json:"execution"`
	Events    []ExecutionEvent  `json:"events"`
}

type WorkflowSummary struct {
	Name           string           `json:"name"`
	Version        string           `json:"version"`
	InitialState   string           `json:"initial_state"`
	ChecksumSHA256 string           `json:"checksum_sha256"`
	States         []map[string]any `json:"states"`
}

type Tenant struct {
	ID        string         `json:"id"`
	Name      string         `json:"name"`
	Status    TenantStatus   `json:"status"`
	Metadata  map[string]any `json:"metadata"`
	CreatedAt string         `json:"created_at"`
	UpdatedAt string         `json:"updated_at"`
}

type StartOptions struct {
	IdempotencyKey string
	CorrelationID  string
	TraceID        string
	Traceparent    string
	TenantID       string
}

type ResumeOptions struct {
	IdempotencyKey string
	TraceID        string
	Traceparent    string
	TenantID       string
}

type RequestOptions struct {
	TraceID     string
	Traceparent string
	TenantID    string
}
