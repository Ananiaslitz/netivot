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
