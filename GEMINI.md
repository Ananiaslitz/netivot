# ktor-sec — Antigravity Workspace Rules

## Project Overview
- **Project**: ktor-sec (Saga Execution Coordinator)
- **Stack**: Kotlin 2.0+ (JVM 21), Ktor 3.x (Netty/CIO), PostgreSQL 16, Flyway, HikariCP, kotlinx.serialization, kaml, CEL (`dev.cel:cel`), Micrometer/Prometheus, OpenTelemetry
- **Description**: Multi-workflow Saga Execution Coordinator driven by declarative YAML state machines (`workflows/*.yml`), following Clean Architecture and DDD principles.

## Git & Version Control Standards
- **Atomic Commits**: Every logical change (feature, fix, refactor, test, docs, or config) MUST be committed separately as a self-contained unit.
- **Conventional Commits (English)**: All commit messages MUST be written in English using the Conventional Commits format:
  - `<type>(<optional scope>): <short imperative description>`
  - Allowed types: `feat`, `fix`, `docs`, `style`, `refactor`, `perf`, `test`, `build`, `ci`, `chore`, `revert`.
  - Use imperative mood, lowercase description, and no trailing period.

## Architecture & Coding Conventions
- Strictly follow Clean Architecture boundaries (`domain` -> `application` -> `infrastructure` / `interfaces`).
- `domain` must have zero framework/infrastructure dependencies (pure Kotlin + CEL/domain ports).
- Never commit secrets, credentials, or local `.env` files.
- Ensure code compiles and tests pass before finalizing changes.
