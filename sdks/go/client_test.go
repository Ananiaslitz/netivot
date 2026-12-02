package ktorsec

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestClientStartResumeGetAndError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if got := r.Header.Get("Authorization"); got != "Bearer jwt-123" {
			t.Fatalf("expected Bearer token, got %q", got)
		}

		w.Header().Set("Content-Type", "application/json")
		switch {
		case r.Method == http.MethodPost && r.URL.Path == "/v1/workflows/pix-cashout/executions":
			if got := r.Header.Get("X-Tenant-Id"); got != "bank-a" {
				t.Fatalf("expected X-Tenant-Id=bank-a, got %q", got)
			}
			if r.Header.Get("Idempotency-Key") == "" || r.Header.Get("X-Correlation-Id") == "" {
				t.Fatal("missing required idempotency/correlation headers")
			}
			w.WriteHeader(http.StatusAccepted)
			_ = json.NewEncoder(w).Encode(ExecutionSnapshot{
				ExecutionID:   "01a285e8-9c4b-7000-b064-1b086ae55afd",
				WorkflowName:  "pix-cashout",
				CurrentState:  "DISPATCH_SPI",
				Status:        StatusWaitingAsync,
				TenantID:      "bank-a",
				CorrelationID: "corr-1",
			})
		case r.Method == http.MethodPost && r.URL.Path == "/v1/workflows/resume/corr-1":
			w.WriteHeader(http.StatusOK)
			_ = json.NewEncoder(w).Encode(ExecutionSnapshot{
				ExecutionID:  "01a285e8-9c4b-7000-b064-1b086ae55afd",
				CurrentState: "COMPLETED_END",
				Status:       StatusCompleted,
			})
		case r.Method == http.MethodPost && r.URL.Path == "/v1/admin/tenants":
			w.WriteHeader(http.StatusForbidden)
			_, _ = w.Write([]byte(`{"error":"TENANT_SUSPENDED","message":"Tenant is suspended"}`))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer srv.Close()

	client := NewClient(srv.URL, WithTenant("bank-a"), WithBearerToken("jwt-123"))
	ctx := context.Background()

	snap, err := client.StartExecution(ctx, "pix-cashout", map[string]any{"amount": 100.0}, &StartOptions{CorrelationID: "corr-1"})
	if err != nil {
		t.Fatalf("unexpected err: %v", err)
	}
	if snap.Status != StatusWaitingAsync {
		t.Fatalf("expected WAITING_ASYNC, got %s", snap.Status)
	}

	resumed, err := client.ResumeExecution(ctx, "corr-1", "SPI_CONFIRMED", nil, nil)
	if err != nil {
		t.Fatalf("unexpected resume err: %v", err)
	}
	if resumed.Status != StatusCompleted {
		t.Fatalf("expected COMPLETED, got %s", resumed.Status)
	}

	_, err = client.CreateTenant(ctx, "x", "X", nil)
	var apiErr *APIError
	if !errors.As(err, &apiErr) || apiErr.StatusCode != 403 || apiErr.Code != "TENANT_SUSPENDED" {
		t.Fatalf("expected typed APIError 403 TENANT_SUSPENDED, got %v", err)
	}
}
