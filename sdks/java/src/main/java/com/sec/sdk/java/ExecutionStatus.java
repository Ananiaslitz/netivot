package com.sec.sdk.java;

public enum ExecutionStatus {
    RUNNING,
    WAITING_ASYNC,
    COMPLETED,
    FAILED,
    COMPENSATING,
    COMPENSATED,
    COMPENSATION_FAILED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == COMPENSATED || this == COMPENSATION_FAILED;
    }
}
