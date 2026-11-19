--------------------------- MODULE SagaCoordinator ---------------------------
EXTENDS Naturals, Sequences

CONSTANTS MaxVersion

VARIABLES
    status,          \* "RUNNING" | "WAITING_ASYNC" | "COMPENSATING" | "COMPLETED" | "COMPENSATED"
    version,         \* Monotonic CAS fencing token (1..MaxVersion)
    holdAcquired,    \* BOOLEAN: ledger hold side-effect active
    holdReleased,    \* BOOLEAN: compensation side-effect executed
    events           \* Sequence of recorded event types

vars == <<status, version, holdAcquired, holdReleased, events>>

TerminalStatuses == {"COMPLETED", "COMPENSATED"}

TypeOK ==
    /\ status \in {"RUNNING", "WAITING_ASYNC", "COMPENSATING", "COMPLETED", "COMPENSATED"}
    /\ version \in 1..MaxVersion
    /\ holdAcquired \in BOOLEAN
    /\ holdReleased \in BOOLEAN

Init ==
    /\ status = "RUNNING"
    /\ version = 1
    /\ holdAcquired = FALSE
    /\ holdReleased = FALSE
    /\ events = <<"WORKFLOW_STARTED">>

\* Step: HOLD_FUNDS succeeds and transitions to DISPATCH_SPI (WAITING_ASYNC)
AcquireHoldAndWait ==
    /\ status = "RUNNING"
    /\ ~holdAcquired
    /\ version < MaxVersion
    /\ holdAcquired' = TRUE
    /\ status' = "WAITING_ASYNC"
    /\ version' = version + 1
    /\ events' = Append(events, "ASYNC_WAITING")
    /\ UNCHANGED holdReleased

\* Concurrent actor 1: /resume arrives with expectedVersion = v
ResumeSuccess(expectedVersion) ==
    /\ status = "WAITING_ASYNC"
    /\ version = expectedVersion          \* CAS guard: WHERE id = ? AND version = ?
    /\ version + 1 < MaxVersion
    /\ status' = "COMPLETED"
    /\ version' = version + 2             \* ASYNC_RESUMED + WORKFLOW_COMPLETED
    /\ events' = Append(Append(events, "ASYNC_RESUMED"), "WORKFLOW_COMPLETED")
    /\ UNCHANGED <<holdAcquired, holdReleased>>

\* Concurrent actor 2: TimeoutSchedulerWorker claims WAITING_ASYNC with CAS
TimeoutClaimAndCompensate(expectedVersion) ==
    /\ status = "WAITING_ASYNC"
    /\ version = expectedVersion          \* FOR UPDATE SKIP LOCKED + CAS
    /\ version + 2 <= MaxVersion
    /\ status' = "COMPENSATED"
    /\ version' = version + 2
    /\ holdReleased' = holdAcquired
    /\ events' = Append(Append(events, "TIMED_OUT"), "COMPENSATED")
    /\ UNCHANGED holdAcquired

\* Concurrent actor 3: ReaperWorker recovers stuck RUNNING execution
ReaperRecoverStuck(expectedVersion) ==
    /\ status = "RUNNING"
    /\ version = expectedVersion
    /\ version < MaxVersion
    /\ status' = "COMPENSATED"
    /\ version' = version + 1
    /\ holdReleased' = holdAcquired
    /\ events' = Append(events, "COMPENSATED")
    /\ UNCHANGED holdAcquired

Next ==
    \/ AcquireHoldAndWait
    \/ \E v \in 1..MaxVersion : ResumeSuccess(v)
    \/ \E v \in 1..MaxVersion : TimeoutClaimAndCompensate(v)
    \/ \E v \in 1..MaxVersion : ReaperRecoverStuck(v)
    \/ UNCHANGED vars

\* Safety Invariant 1: Never both COMPLETED and holdReleased (no split-brain)
NoSplitBrain ==
    ~(status = "COMPLETED" /\ holdReleased)

\* Safety Invariant 2: If compensated after hold was acquired, hold MUST be released
CompensationConsistency ==
    (status = "COMPENSATED" /\ holdAcquired) => holdReleased

\* Safety Invariant 3: Terminal states are irreversible
TerminalIrreversibility ==
    [][status \in TerminalStatuses => status' = status]_vars

Spec == Init /\ [][Next]_vars
=============================================================================
