# Changelog

All notable changes to **ktor-sec** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] - 2026-12-17

### Added
- Declarative YAML Saga Execution Coordinator (`task`, `async_wait`, `parallel`, `end`) with CEL (`dev.cel:cel`) transition evaluation and LIFO compensation.
- PostgreSQL 16 persistence with Flyway migrations (`V1`–`V7`), `FOR UPDATE SKIP LOCKED` workers (`TimeoutSchedulerWorker`, `ReaperWorker`, `OutboxPublisherWorker`, `RetentionWorker`), and CAS optimistic locking.
- Transactional Outbox with CloudEvents 1.0 webhook delivery.
- Logical multi-tenancy (`tenant_id`), LGPD field masking + AES-256-GCM encryption (`SensitiveDataProtector`), and JWT HS256 RBAC (`SEC_VIEWER`, `SEC_EXECUTOR`, `SEC_ADMIN`).
- OpenAPI 3.1 (`/docs`), embedded Admin Console (`/admin`), offline `WorkflowCli`, Kotlin Client SDK (`KtorSecClient`), Helm Chart, and Grafana/Prometheus observability pack.
