---
title: SDKs, CLI & API Contracts
sidebar_position: 8
---

# SDKs, CLI & API Contracts

## Kotlin Client SDK (`netivot-sdk`)

```kotlin
val client = NetivotClient(
    baseUrl = "http://localhost:8080",
    tenantId = "bank-a",
    bearerToken = jwtToken
)

val started = client.startExecution(
    workflowName = "pix-cashout",
    payload = buildJsonObject { put("amount", JsonPrimitive(250.0)) }
)
```

## Polyglot SDKs (`sdks/` — Experimental)

Experimental client SDKs are provided under `sdks/` for:
- **Java 21** (`sdks/java`)
- **Go** (`sdks/go`)
- **TypeScript** (`sdks/typescript`)
- **PHP 8.2+** (`sdks/php`)

## Offline CLI (`netivot-cli`)

Validate all workflow YAML files, check CEL syntax, and render Mermaid diagrams in CI/CD without starting a database:

```bash
docker run --rm -v "${PWD}:/workspace" -w /workspace \
  gradle:8.14-jdk21 gradle validateWorkflows --no-daemon
```

## API & AsyncAPI Contracts

- **OpenAPI 3.1 Spec:** `/openapi.yaml` (Swagger UI at `/docs`)
- **AsyncAPI 3.0 Spec:** `/asyncapi.yaml` (AsyncAPI UI at `/asyncapi`)
- **Prometheus Metrics:** `/metrics`
- **Health Probes:** `/health/live`, `/health/ready`, `/health`
