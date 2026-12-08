package ktorsec

import "fmt"

// APIError represents an HTTP error returned by the ktor-sec server.
type APIError struct {
	StatusCode int    `json:"-"`
	Code       string `json:"error"`
	Message    string `json:"message"`
}

func (e *APIError) Error() string {
	return fmt.Sprintf("ktor-sec: [%d] %s: %s", e.StatusCode, e.Code, e.Message)
}

func (e *APIError) IsConflict() bool {
	return e.StatusCode == 409
}

func (e *APIError) IsRetryable() bool {
	return e.StatusCode == 429 || e.StatusCode == 502 || e.StatusCode == 503 || e.StatusCode == 504 ||
		(e.StatusCode == 409 && e.Code == "OPTIMISTIC_LOCK_CONFLICT")
}
