# Vetogate Helm Chart

Production-shaped Helm 3 chart for deploying the standalone **Vetogate MCP Security Gateway** (`vetogate-gateway`) on Kubernetes against an **existing** PostgreSQL database and Redis instance.

The chart does not deploy PostgreSQL or Redis. It overrides the container image's default `demo` profile entrypoint (`java -jar /app/gateway.jar`) so that developer login and demo secrets never run in Kubernetes.

## Prerequisites

- Kubernetes 1.24+
- Helm 3.12+
- An existing PostgreSQL database (for approvals, schema pins, and the hash-chained audit log)
- An existing Redis instance (for budget counters and the loop breaker)
- An OIDC / OAuth 2.0 Identity Provider issuing JWTs for agents and approvers

## Installation

### 1. Create the required Kubernetes Secrets

This chart intentionally does not accept plaintext secrets in `values.yaml`. Create the Secrets in your target namespace first (or provision them via External Secrets Operator, Sealed Secrets, or Vault):

```bash
kubectl create namespace vetogate

# PostgreSQL password
kubectl -n vetogate create secret generic vetogate-db \
  --from-literal=password='REPLACE_WITH_STRONG_DB_PASSWORD'

# Multi-round MCP request-state signing secret (must be at least 32 bytes)
kubectl -n vetogate create secret generic vetogate-request-state \
  --from-literal=request-state-secret="$(openssl rand -base64 32)"

# Optional: only required if slack.enabled=true
kubectl -n vetogate create secret generic vetogate-slack \
  --from-literal=bot-token='xoxb-REPLACE_ME' \
  --from-literal=signing-secret='REPLACE_ME'
```

### 2. Create a values file

Save your deployment settings in `my-values.yaml`:

```yaml
database:
  url: "jdbc:postgresql://postgres.database.svc.cluster.local:5432/vetogate"
  username: "vetogate"
  existingSecret: "vetogate-db"
  passwordKey: "password"

redis:
  host: "redis.cache.svc.cluster.local"
  port: 6379

requestStateSecret:
  existingSecret: "vetogate-request-state"
  key: "request-state-secret"

auth:
  issuerUri: "https://idp.example.com"
  audiences:
    - "vetogate"
  ui:
    oidc:
      issuer: "https://idp.example.com"
      clientId: "vetogate-ui"

policy:
  inline: |
    version: "2026-12-18.1"
    rules:
      - id: read-only
        tools: ["payments.get_balance"]
        effect: allow
        risk: LOW
      - id: high-value-refund
        tools: ["payments.refund_payment"]
        when:
          - arg: amount
            op: gt
            value: 1000
        effect: allow
        risk: HIGH
      - id: deny-all
        tools: ["*"]
        effect: deny

upstreams:
  payments:
    url: "https://payments.internal.svc.cluster.local/mcp"

approval:
  uiBaseUrl: "https://vetogate.example.com/approvals"

ingress:
  enabled: true
  className: "nginx"
  hosts:
    - host: "vetogate.example.com"
      paths:
        - path: "/"
          pathType: "Prefix"
  tls:
    - secretName: "vetogate-tls"
      hosts:
        - "vetogate.example.com"
```

### 3. Install and verify

```bash
helm upgrade --install vetogate ./deploy/helm/vetogate \
  --namespace vetogate \
  -f my-values.yaml

helm test vetogate --namespace vetogate
```

### One release per tenant (physical isolation)

Multi-tenant mode isolates tenants logically inside one gateway (ADR-013). When a tenant needs its
own process, database and Redis, install one release per tenant instead, each in its own
namespace with its own Secrets, policy, upstreams, `auth.audiences` and NetworkPolicy:

```bash
helm upgrade --install vetogate deploy/helm/vetogate -n tenant-acme -f values-acme.yaml
helm upgrade --install vetogate deploy/helm/vetogate -n tenant-globex -f values-globex.yaml
```

### Local test with kind

[`deploy/helm/kind/`](../kind/README.md) installs the chart on a local kind cluster with demo
PostgreSQL, Redis, upstreams and identity provider, and runs the demo agent end to end.

### Linting and template rendering

```bash
helm lint deploy/helm/vetogate -f deploy/helm/vetogate/ci/test-values.yaml
helm template vetogate deploy/helm/vetogate -f deploy/helm/vetogate/ci/test-values.yaml
```

## Key Configuration Values

| Key | Type | Default | Description |
|---|---|---|---|
| `replicaCount` | int | `2` | Number of gateway replicas (ignored when `autoscaling.enabled` is `true`). |
| `image.repository` | string | `"vetogate/gateway"` | Gateway container image repository. |
| `image.tag` | string | `""` (`Chart.appVersion`) | Container image tag. |
| `image.pullPolicy` | string | `"IfNotPresent"` | Image pull policy. |
| `imagePullSecrets` | list | `[]` | Image pull secrets for private registries. |
| `args` | list | `[]` | Extra CLI arguments appended to `java -jar /app/gateway.jar`. |
| `database.url` | string | `""` | **Required.** JDBC URL of the existing PostgreSQL database. |
| `database.username` | string | `""` | **Required.** PostgreSQL username. |
| `database.existingSecret` | string | `""` | **Required.** Existing Secret containing the database password. |
| `database.passwordKey` | string | `"password"` | Key inside `database.existingSecret`. |
| `redis.host` | string | `""` | Hostname of the existing Redis instance. |
| `redis.port` | int | `6379` | Port of the existing Redis instance. |
| `requestStateSecret.existingSecret` | string | `""` | **Required.** Existing Secret holding the >= 32-byte MCP request-state secret. |
| `requestStateSecret.key` | string | `"request-state-secret"` | Key inside `requestStateSecret.existingSecret`. |
| `auth.issuerUri` | string | `""` | OIDC issuer URI for JWT validation (either `issuerUri` or `jwkSetUri` is **required**). |
| `auth.jwkSetUri` | string | `""` | JWK Set URI for JWT validation (either `issuerUri` or `jwkSetUri` is **required**). |
| `auth.audiences` | list | `[]` | Expected JWT `aud` claim values. |
| `auth.ui.oidc.issuer` | string | `""` | Browser-reachable OIDC issuer for approval UI login (must be set with `clientId`). |
| `auth.ui.oidc.clientId` | string | `""` | Public OAuth 2.0 client ID for approval UI login (must be set with `issuer`). |
| `auth.ui.oidc.scope` | string | `""` | Optional OIDC scopes (gateway defaults to `openid vetogate:approve vetogate:audit`). |
| `policy.inline` | string | deny-all YAML | Inline policy mounted read-only at `/config/policy.yml`. Changes roll pods via checksum. |
| `policy.existingConfigMap` | string | `""` | Existing ConfigMap name for policy (takes precedence over `policy.inline`). |
| `policy.key` | string | `"policy.yml"` | Key inside `policy.existingConfigMap`. |
| `upstreams` | map | `{}` | Map of upstream name (`^[a-z0-9]+$`) to `{ url: ... }`, rendered as `VETOGATE_UPSTREAMS_<NAME>_URL`. |
| `approval.uiBaseUrl` | string | `""` | External base URL of the approval screen (`VETOGATE_APPROVAL_UIBASEURL`). |
| `slack.enabled` | bool | `false` | Enable Slack approval integration. |
| `slack.channel` | string | `""` | Slack channel ID (required when `slack.enabled` is `true`). |
| `slack.existingSecret` | string | `""` | Existing Secret holding Slack bot token and signing secret. |
| `slack.botTokenKey` | string | `"bot-token"` | Key for Slack bot token in `slack.existingSecret`. |
| `slack.signingSecretKey` | string | `"signing-secret"` | Key for Slack signing secret in `slack.existingSecret`. |
| `slack.approvers` | map | `{}` | Map of Slack user ID to Vetogate username. Passed as `SPRING_APPLICATION_JSON` so upper-case Slack IDs keep their case; do not set that variable in `extraEnv` too. |
| `pii.enabled` | bool | `false` | Enable PII masking in tool outputs and approval views. |
| `javaOpts` | string | `"-XX:MaxRAMPercentage=75"` | Value for `JAVA_TOOL_OPTIONS`. |
| `extraEnv` | list | `[]` | Additional Kubernetes `EnvVar` items (use Spring Boot relaxed binding for any gateway property). |
| `extraEnvFrom` | list | `[]` | Additional Kubernetes `EnvFromSource` items. |
| `resources` | object | `250m`/`512Mi` req, `1Gi` mem limit | Container CPU/memory requests and limits (no CPU limit by default). |
| `service.type` | string | `"ClusterIP"` | Kubernetes Service type. |
| `service.port` | int | `80` | Service port forwarding to container port `8080`. |
| `ingress.enabled` | bool | `false` | Enable Kubernetes Ingress (`networking.k8s.io/v1`). |
| `podDisruptionBudget.enabled` | bool | `true` | Enable `PodDisruptionBudget` (`minAvailable: 1`). |
| `autoscaling.enabled` | bool | `false` | Enable `HorizontalPodAutoscaler` (`autoscaling/v2` on CPU). |
| `serviceAccount.create` | bool | `true` | Create a dedicated ServiceAccount (`automountServiceAccountToken: false`). |
| `networkPolicy.enabled` | bool | `false` | Enable `NetworkPolicy` restricting ingress (8080) and egress (DNS, Postgres, Redis, upstreams). |
| `startupProbe` | object | `/api/ui/config`, 30×5s | Startup probe allowing up to 150 s for JVM startup and Flyway migrations. |
| `readinessProbe` | object | `/api/ui/config`, 10s | Readiness probe on the public UI config endpoint. |
| `livenessProbe` | object | `/api/ui/config`, 15s | Liveness probe on the public UI config endpoint. |

## Upgrade Notes

- **Database migrations (Flyway):** Vetogate runs Flyway migrations automatically on startup (using the `vetogate_schema_history` table). When running multiple replicas (`replicaCount: 2` by default), the first pod to start acquires Flyway's PostgreSQL lock and runs pending migrations while other replicas wait on the lock until migrations complete.
- **Startup probe headroom:** The default `startupProbe` allows 150 seconds (`failureThreshold: 30`, `periodSeconds: 5`) before Kubernetes restarts a pod. If a release includes a large schema migration, increase `startupProbe.failureThreshold` before upgrading and always back up PostgreSQL first.
- **Policy reloads:** When using `policy.inline`, the Deployment includes a `checksum/policy` pod template annotation so updating the inline policy automatically triggers a rolling restart. When using `policy.existingConfigMap`, trigger a rollout after editing the ConfigMap (`kubectl rollout restart deployment/<fullname>`).

## Security Notes

- **No demo profile or dev login:** The chart overrides the image's default `ENTRYPOINT` to `["java", "-jar", "/app/gateway.jar"]`, ensuring `--spring.profiles.active=demo` and `vetogate.security.dev-login` are never enabled.
- **Secrets management:** Database passwords, the MCP request-state signing secret, and Slack credentials must be referenced from existing Kubernetes Secrets; `values.schema.json` explicitly rejects a plaintext `database.password` field.
- **Fail-closed default policy:** The default `policy.inline` denies all tools until you define explicit allow rules.
- **Hardened container runtime:** Pods run as the non-root `vetogate` user (UID/GID 10001, set as `runAsUser`/`runAsGroup`) with `runAsNonRoot: true`, `allowPrivilegeEscalation: false`, `readOnlyRootFilesystem: true` (with an `emptyDir` mounted at `/tmp`), `capabilities.drop: ["ALL"]`, `seccompProfile.type: RuntimeDefault`, and `automountServiceAccountToken: false`.
- **Network & TLS isolation:** Terminate TLS at your Ingress controller (or service mesh) so bearer tokens are never sent in plaintext, and enable `networkPolicy.enabled: true` with explicit `ingress.from` and `egress.*.to` peer selectors. Remember to allow HTTPS egress (via `networkPolicy.egress.extraEgress`) to your OIDC IdP / JWKS endpoint and Slack API when enabled.
- **Audit checkpoints:** For production tamper detection of the audit chain, configure `vetogate.audit.checkpoint.*` (e.g. `VETOGATE_AUDIT_CHECKPOINT_FILE` and `VETOGATE_AUDIT_CHECKPOINT_SECRET` via `extraEnv`) or export checkpoints externally.
