---
slug: /
title: Netivot Overview
sidebar_position: 1
---

# Netivot — PostgreSQL-Native Declarative Saga Engine

**Netivot** is a lightweight, CNCF-aligned **Saga Execution Coordinator (SEC)** built with **Kotlin 2.1+**, **Ktor 3.x**, **PostgreSQL 16**, and **CEL (Common Expression Language)**.

> **Why Netivot?** Run durable workflows with **guaranteed LIFO compensation** using **only 1 JVM service + PostgreSQL 16**—no external workflow cluster, Cassandra, or Elasticsearch required.

## Netivot vs. Temporal vs. Camunda 8

| Dimension | Netivot | Temporal | Camunda 8 (Zeebe) |
|---|---|---|---|
| **Authoring Model** | Declarative **YAML + CEL** state machines | *Code-first* durable execution SDKs | **BPMN 2.0** visual/XML models |
| **Minimum Infra** | **1 JVM service + PostgreSQL 16** | Temporal Cluster + DB + Elasticsearch | Zeebe Brokers + Operate + Tasklist + Elastic |
| **Compensation** | Native per-step `compensation:` (LIFO rollback) | Manual saga pattern in workflow code | BPMN compensation boundary events |
| **Best Fit** | Regulated/financial sagas needing zero-new-infra & fast onboarding | Long-running code workflows at massive scale | Enterprise BPMN process automation |

## Module Maturity

| Module | Status | Responsibility |
|---|---|---|
| `netivot-contracts` | **GA** | Shared DTOs, `ExecutionStatus`, `EventType` |
| `netivot-core` | **GA** | Pure Domain (`SagaEngine`, `CompensationEngine`, `GraphValidator`, CEL, `UuidV7`) |
| `netivot-server` | **GA** | Ktor Netty Server, Postgres/Flyway, Workers, Security, REST & Air-Gap Admin UI |
| `netivot-cli` | **GA** | Offline CLI (`validate`, `mermaid`, `eval-cel`) |
| `netivot-sdk` | **GA** | Lightweight Kotlin Client SDK (`NetivotClient`) |
| `charts/netivot` | **GA** | Kubernetes Helm Chart (HPA, PDB, NetworkPolicy, ServiceMonitor) |
| `sdks/` | **Experimental** | Polyglot SDKs (Java 21, Go, TypeScript, PHP 8.2+) |
