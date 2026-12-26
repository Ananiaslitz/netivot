---
title: Kubernetes & Helm Operations
sidebar_position: 6
---

# Kubernetes & Helm Operations

Netivot ships with a production-hardened Helm chart at `charts/netivot/` featuring non-root containers (`UID 1000`), `readOnlyRootFilesystem`, `seccompProfile: RuntimeDefault`, HPA v2, PDB, `ServiceMonitor`, `NetworkPolicy`, `TopologySpreadConstraints`, and optional KEDA / SPIFFE CSI.

## Quick Install

```bash
# 1. Create the database credentials secret (keys must be 'username' and 'password')
kubectl create secret generic netivot-db-secret \
  --from-literal=username=netivot \
  --from-literal=password=change-me-in-production

# 2. Install Netivot pointing to your PostgreSQL 16 service
helm upgrade --install netivot ./charts/netivot \
  --set database.url="jdbc:postgresql://postgres-postgresql:5432/netivot" \
  --set autoscaling.minReplicas=2

# 3. Port-forward and open the Air-Gap Admin Console
kubectl port-forward svc/netivot 8080:8080
```

## Air-Gapped Admin Console

`/admin` bundles compiled Tailwind CSS (`/admin/assets/tailwind.min.css`) and Mermaid (`/admin/assets/mermaid.min.js`) directly inside the server JAR with `Cache-Control: public, max-age=3600`—requiring zero external internet egress to operate.

## Key `values.yaml` Parameters

| Key | Default | Description |
|---|---|---|
| `autoscaling.enabled` | `true` | HPA (`minReplicas: 2`, `maxReplicas: 10`, target CPU `75%`) |
| `env.DB_POOL_SIZE` | `"16"` | HikariCP max pool size per pod |
| `env.MAX_CONCURRENT_EXECUTIONS` | `"24"` | Coroutine semaphore limit per pod |
| `env.START_OUTBOX_WORKER` | `"true"` | Enables CloudEvents 1.0 outbox publisher |
| `env.START_RETENTION_WORKER` | `"true"` | Enables terminal execution cleanup |
| `keda.enabled` | `false` | Optional KEDA `ScaledObject` for Kafka consumer lag |
| `spiffe.enabled` | `false` | Optional SPIFFE workload identity socket mount |
