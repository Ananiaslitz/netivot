# Netivot C4 Architecture (Structurizr DSL)

This directory contains the [Structurizr DSL](https://structurizr.com/dsl) C4 architecture model for **Netivot** (`workspace.dsl`), covering:

- **System Context**: Actors (`Platform Engineer / SRE`, `Client Application / Microservice`) and external systems (`Downstream HTTP Services`, `Apache Kafka`, `OIDC / JWKS Identity Provider`, `Observability Stack`, `OPA Policy Engine`).
- **Container View**: `netivot-server`, `CNCF Admin Console`, `Background Workers`, `PostgreSQL 16`, `netivot-cli`, and `netivot-sdk` & polyglot SDKs.
- **Component View**: Clean Architecture layers inside `netivot-server` (`Interfaces`, `Application`, `Domain`, `Infrastructure`).
- **Dynamic Views**:
  1. `AsyncSagaHappyPath` (`start -> 202 Accepted -> resume -> 200 OK`)
  2. `TimeoutAndLifoCompensation` (timeout detection & LIFO rollback)
- **Deployment View**: `Kubernetes` deployment matching `charts/netivot/values.yaml`.

## View Interactively with Structurizr Lite

Run Structurizr Lite via Docker from the repository root:

```bash
docker run --rm -p 8081:8080 -v "${PWD}/docs/architecture:/usr/local/structurizr" structurizr/lite
```

Then open **http://localhost:8081** in your browser.

## Validate the DSL with Structurizr CLI

Validate `workspace.dsl` syntax, identifiers, and view references before committing:

```bash
docker run --rm -v "${PWD}/docs/architecture:/usr/local/structurizr" structurizr/cli validate -workspace /usr/local/structurizr/workspace.dsl
```
