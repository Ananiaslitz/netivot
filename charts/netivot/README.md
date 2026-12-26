# Netivot Helm Chart (`charts/netivot`)

Official Kubernetes Helm chart for **Netivot**, a PostgreSQL-native declarative Saga Execution Coordinator.

---

## 1. Quick Start (`kind` / `minikube` / Kubernetes)

### Prerequisites
- Kubernetes `1.26+`
- Helm `3.12+`
- An accessible PostgreSQL 16 instance (e.g. CloudNativePG, Bitnami PostgreSQL, or RDS)

### Install in 3 Commands

```bash
# 1. Create the database credentials secret (keys must be 'username' and 'password')
kubectl create secret generic netivot-db-secret \
  --from-literal=username=netivot \
  --from-literal=password=change-me-in-production

# 2. Install Netivot pointing to your PostgreSQL service
helm upgrade --install netivot ./charts/netivot \
  --set database.url="jdbc:postgresql://postgres-postgresql:5432/netivot" \
  --set autoscaling.minReplicas=2

# 3. Verify readiness & open the CNCF Admin Console locally
kubectl rollout status deployment/netivot
kubectl port-forward svc/netivot 8080:8080
# Open http://localhost:8080/admin
```

---

## 2. Key Configuration Parameters (`values.yaml`)

| Key | Default | Description |
|---|---|---|
| `replicaCount` | `2` | Initial pod count (ignored when `autoscaling.enabled=true`) |
| `image.repository` | `ghcr.io/ananiaslitz/netivot` | Container image repository |
| `image.tag` | `"1.0.0"` | Container image tag |
| `service.type` | `ClusterIP` | Kubernetes Service type |
| `service.port` | `8080` | HTTP port (`/v1/*`, `/admin`, `/metrics`, `/health/*`) |
| `resources.requests` | `500m` CPU / `768Mi` RAM | Pod resource requests |
| `resources.limits` | `2000m` CPU / `1536Mi` RAM | Pod resource limits |
| `autoscaling.enabled` | `true` | Enables HPA (`minReplicas: 2`, `maxReplicas: 10`, target CPU `75%`) |
| `pdb.enabled` | `true` | Enables PodDisruptionBudget (`minAvailable: 1`) |
| `serviceMonitor.enabled` | `false` | Enables Prometheus Operator `ServiceMonitor` (`15s` scrape) |
| `database.url` | `jdbc:postgresql://postgres:5432/netivot` | PostgreSQL 16 JDBC URL |
| `database.existingSecret` | `netivot-db-secret` | Secret containing `DB_USER` and `DB_PASSWORD` |
| `env.DB_POOL_SIZE` | `"16"` | HikariCP max pool size per pod |
| `env.MAX_CONCURRENT_EXECUTIONS` | `"24"` | Coroutine semaphore limit per pod |
| `env.TIMEOUT_POLL_INTERVAL_MS` | `"500"` | `SKIP LOCKED` timeout poller interval |
| `env.START_OUTBOX_WORKER` | `"true"` | Enables CloudEvents 1.0 outbox publisher |
| `env.START_RETENTION_WORKER` | `"true"` | Enables terminal execution cleanup |
| `networkPolicy.enabled` | `true` | Restricts egress to Postgres (`5432`), Kafka (`9092`), OTel (`4317`) |
| `topologySpreadConstraints.enabled` | `true` | Spreads pods across availability zones/nodes |
| `keda.enabled` | `false` | Optional KEDA `ScaledObject` for Kafka consumer lag |
| `spiffe.enabled` | `false` | Optional SPIFFE workload identity socket mount |

---

## 3. Production Sizing Reminder

With `autoscaling.maxReplicas=10` and `env.DB_POOL_SIZE=16`, pods can open up to **160 PostgreSQL connections**. Ensure your PostgreSQL `max_connections >= 200` (or use PgBouncer), or tune `env.DB_POOL_SIZE` down accordingly. See [docs/benchmarks.md](../../docs/benchmarks.md) for the full sizing guide.
