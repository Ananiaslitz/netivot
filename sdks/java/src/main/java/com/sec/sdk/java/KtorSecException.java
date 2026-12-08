package com.sec.sdk.java;

public class KtorSecException extends RuntimeException {
    private final int statusCode;
    private final String errorCode;

    public KtorSecException(int statusCode, String errorCode, String message) {
        super("[" + statusCode + "] " + errorCode + ": " + message);
        this.statusCode = statusCode;
        this.errorCode = errorCode;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public boolean isConflict() {
        return statusCode == 409;
    }

    public boolean isRetryable() {
        return statusCode == 429 || statusCode == 502 || statusCode == 503 || statusCode == 504
            || (statusCode == 409 && "OPTIMISTIC_LOCK_CONFLICT".equals(errorCode));
    }
}
