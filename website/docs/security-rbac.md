---
title: Security, RBAC & Multi-Tenancy
sidebar_position: 5
---

# Security, RBAC & Multi-Tenancy

## Authentication & RBAC (`AUTH_ENABLED=true`)

Netivot supports both **HS256** (`JWT_SECRET` >= 32 chars) and **RS256 OIDC JWKS** (`OIDC_JWKS_URL`, `JWT_ISSUER`, `JWT_AUDIENCE`).

| Role | Allowed Operations |
|---|---|
| `SEC_VIEWER` | Read-only `GET /v1/*` (Executions, Timelines, Observability, `/v1/auth/me`) |
| `SEC_EXECUTOR` | `SEC_VIEWER` + `POST` workflow start, async resume, signals, human tasks, worker tasks |
| `SEC_ADMIN` | Full access to `/v1/admin/*` (Retry, Compensate, Time-Travel Reset, Flags, Rollouts, Tenants, DLQ) |

### Identity Discovery & Admin Console Enforcement

`GET /v1/auth/me` returns the caller's `subject`, `tenant_id`, `roles`, and `auth_enabled` state. The Admin Console (`/admin`) uses this to:
- Hide/disable actions and views outside the user's role.
- Lock all tenant selectors (`filterTenant`, `simTenant`, `modalTenant`, etc.) to the authenticated `tenant_id`.

## Multi-Tenant Isolation

- **Tenancy Modes:** `STRICT` (requires pre-registered `ACTIVE` tenant) or `AUTO_PROVISION`.
- **Cross-Tenant Guards:** Tenant-scoped `SEC_ADMIN` tokens cannot read or mutate other tenants' executions, feature flags, rollouts, tenant records, or global outbox DLQs (reserved for platform admin `"default"`).

## LGPD Masking & Key Ring Rotation

- Set `MASK_FIELDS` (e.g. `cpf,pix_key`) to mask sensitive fields before persisting `workflow_events`.
- Set `ENCRYPTION_KEYS="v1:<b64>,v2:<b64>"` and `ENCRYPTION_ACTIVE_KEY_ID="v2"` for zero-downtime AES-256-GCM key rotation.
- Optional **OPA Policy Engine** (`OPA_URL`) provides fail-closed authorization on sensitive admin actions.
