package ktorsec

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

type Client struct {
	baseURL     string
	tenantID    string
	bearerToken string
	httpClient  *http.Client
}

type Option func(*Client)

func WithTenant(tenantID string) Option {
	return func(c *Client) {
		if strings.TrimSpace(tenantID) != "" {
			c.tenantID = tenantID
		}
	}
}

func WithBearerToken(token string) Option {
	return func(c *Client) { c.bearerToken = token }
}

func WithHTTPClient(httpClient *http.Client) Option {
	return func(c *Client) {
		if httpClient != nil {
			c.httpClient = httpClient
		}
	}
}

func NewClient(baseURL string, opts ...Option) *Client {
	c := &Client{
		baseURL:    strings.TrimRight(baseURL, "/"),
		tenantID:   "default",
		httpClient: &http.Client{Timeout: 15 * time.Second},
	}
	for _, opt := range opts {
		opt(c)
	}
	return c
}

func (c *Client) StartExecution(ctx context.Context, workflowName string, payload any, opts *StartOptions) (*ExecutionSnapshot, error) {
	idem := newUUID()
	corr := newUUID()
	tenant := c.tenantID
	trace := ""
	if opts != nil {
		if opts.IdempotencyKey != "" {
			idem = opts.IdempotencyKey
		}
		if opts.CorrelationID != "" {
			corr = opts.CorrelationID
		}
		if opts.TenantID != "" {
			tenant = opts.TenantID
		}
		trace = opts.TraceID
	}

	headers := map[string]string{
		"Idempotency-Key": idem,
		"X-Correlation-Id": corr,
		"X-Tenant-Id":     tenant,
	}
	if trace != "" {
		headers["X-Trace-Id"] = trace
	}

	var out ExecutionSnapshot
	path := "/v1/workflows/" + url.PathEscape(workflowName) + "/executions"
	if err := c.doJSON(ctx, http.MethodPost, path, payload, headers, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) ResumeExecution(ctx context.Context, correlationID, event string, data map[string]any, opts *ResumeOptions) (*ExecutionSnapshot, error) {
	idem := newUUID()
	tenant := c.tenantID
	if opts != nil {
		if opts.IdempotencyKey != "" {
			idem = opts.IdempotencyKey
		}
		if opts.TenantID != "" {
			tenant = opts.TenantID
		}
	}
	if data == nil {
		data = map[string]any{}
	}
	body := map[string]any{"event": event, "data": data}
	headers := map[string]string{
		"Idempotency-Key": idem,
		"X-Tenant-Id":     tenant,
	}

	var out ExecutionSnapshot
	path := "/v1/workflows/resume/" + url.PathEscape(correlationID)
	if err := c.doJSON(ctx, http.MethodPost, path, body, headers, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) GetExecution(ctx context.Context, executionID string) (*ExecutionDetails, error) {
	headers := map[string]string{"X-Tenant-Id": c.tenantID}
	var out ExecutionDetails
	path := "/v1/executions/" + url.PathEscape(executionID)
	if err := c.doJSON(ctx, http.MethodGet, path, nil, headers, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) ListWorkflows(ctx context.Context) ([]WorkflowSummary, error) {
	var out []WorkflowSummary
	if err := c.doJSON(ctx, http.MethodGet, "/v1/workflows", nil, nil, &out); err != nil {
		return nil, err
	}
	return out, nil
}

func (c *Client) ForceCompensate(ctx context.Context, executionID, reason string) (*ExecutionSnapshot, error) {
	var out ExecutionSnapshot
	path := "/v1/admin/executions/" + url.PathEscape(executionID) + "/compensate"
	if err := c.doJSON(ctx, http.MethodPost, path, map[string]string{"reason": reason}, nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) RetryExecution(ctx context.Context, executionID string) (*ExecutionSnapshot, error) {
	var out ExecutionSnapshot
	path := "/v1/admin/executions/" + url.PathEscape(executionID) + "/retry"
	if err := c.doJSON(ctx, http.MethodPost, path, nil, nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) CreateTenant(ctx context.Context, id, name string, metadata map[string]any) (*Tenant, error) {
	if metadata == nil {
		metadata = map[string]any{}
	}
	var out Tenant
	body := map[string]any{"id": id, "name": name, "metadata": metadata}
	if err := c.doJSON(ctx, http.MethodPost, "/v1/admin/tenants", body, nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) ListTenants(ctx context.Context) ([]Tenant, error) {
	var out []Tenant
	if err := c.doJSON(ctx, http.MethodGet, "/v1/admin/tenants", nil, nil, &out); err != nil {
		return nil, err
	}
	return out, nil
}

func (c *Client) UpdateTenantStatus(ctx context.Context, tenantID, status string) (*Tenant, error) {
	var out Tenant
	path := "/v1/admin/tenants/" + url.PathEscape(tenantID) + "/status"
	if err := c.doJSON(ctx, http.MethodPatch, path, map[string]string{"status": status}, nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) doJSON(ctx context.Context, method, path string, body any, headers map[string]string, out any) error {
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return fmt.Errorf("ktor-sec: marshal request: %w", err)
		}
		reader = bytes.NewReader(raw)
	}

	req, err := http.NewRequestWithContext(ctx, method, c.baseURL+path, reader)
	if err != nil {
		return fmt.Errorf("ktor-sec: build request: %w", err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if c.bearerToken != "" {
		req.Header.Set("Authorization", "Bearer "+c.bearerToken)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return fmt.Errorf("ktor-sec: http call: %w", err)
	}
	defer resp.Body.Close()

	respBytes, err := io.ReadAll(resp.Body)
	if err != nil {
		return fmt.Errorf("ktor-sec: read response: %w", err)
	}

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		apiErr := &APIError{StatusCode: resp.StatusCode, Code: fmt.Sprintf("HTTP_%d", resp.StatusCode), Message: string(respBytes)}
		_ = json.Unmarshal(respBytes, apiErr)
		return apiErr
	}

	if out != nil && len(respBytes) > 0 {
		if err := json.Unmarshal(respBytes, out); err != nil {
			return fmt.Errorf("ktor-sec: decode response: %w", err)
		}
	}
	return nil
}

func newUUID() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%08x-%04x-%04x-%04x-%012x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}
