---
title: Feature Flags 2.0 & Canary Rollouts
sidebar_position: 12
---

# Feature Flags 2.0, Canary Rollouts & OpenFeature

Netivot includes a built-in deterministic evaluation engine (`FeatureFlagEvaluator`) and an **OpenFeature** provider (`NetivotOpenFeatureProvider`) for routing workflow versions and dynamic CEL conditions.

## Deterministic Evaluation Pipeline

```mermaid
flowchart TD
    Req["StartWorkflowUseCase / Evaluate API"] --> Tenant["Check Tenant Override (tenant_id)"]
    Tenant --> Rules["Evaluate CEL Targeting Rules (ConditionEvaluator)"]
    Rules -- "Rule matched" --> Out["Return Variant / Value"]
    Rules -- "No rule match" --> Bucket["Deterministic Hash(flagKey + salt + stickinessKey) % 100"]
    Bucket --> Pct{"Bucket < rollout_percentage?"}
    Pct -- "Yes" --> Var["Assign A/B/n Variant by Weight"]
    Pct -- "No" --> Default["Return Baseline / Default"]
```

## Key Capabilities

- **Monotonic Deterministic Bucketing:** Uses `correlation_id` (or custom `stickiness_key`) + `salt` so increasing rollout percentage from `10%` -> `25%` never flips already-bucketed executions.
- **A/B/n Variants & CEL Rules:** Route VIP accounts, high-value Pix transactions, or specific regions deterministically, with evaluated flags injected into `_flags` and `_flag_variants` (sanitized from external caller input).
- **Canary Workflow Rollouts:** Route a percentage of traffic for `workflowName` from `baseline_version` to `target_version` per tenant (`PUT /v1/admin/rollouts/{workflowName}`).
- **OpenFeature Integration:** `NetivotOpenFeatureProvider` exposes Netivot flags via the CNCF OpenFeature Java SDK.
