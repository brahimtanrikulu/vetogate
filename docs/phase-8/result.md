# Post-MVP — result

Date: 18 December 2026. State: on `main` after `v0.1.0`, not released yet.

## What was built

| Item | Where | Decision record |
|---|---|---|
| OIDC sign-in for approvers (Authorization Code + PKCE) and a local demo identity provider | `ui/`, `vetogate-ui`, `vetogate-demo-idp`, `compose.oidc.yaml` | [ADR-008](../adr/ADR-008-oidc-approver-sign-in.md) |
| Slack approval | `slack/` | [ADR-009](../adr/ADR-009-slack-approval.md) |
| PII masking | `pii/` | [ADR-010](../adr/ADR-010-pii-masking.md) |
| OPA adapter | `policy/` (`PolicyDecider`, `OpaPolicyDecider`), `docs/examples/opa/` | [ADR-011](../adr/ADR-011-opa-adapter.md) |
| Tracing (Micrometer Observation, OTLP) | `observability/`, gateway `otel` profile | [ADR-012](../adr/ADR-012-tracing.md) |
| Helm chart | `deploy/helm/vetogate/` | chart README |
| Multi-tenant mode | `tenancy/`, migration V3 | [ADR-013](../adr/ADR-013-multi-tenancy.md) |

Fixes for gaps noted in earlier phases:
- **Stuck executions:** an approved call left in `RUNNING` becomes `UNKNOWN` after
  `vetogate.approval.stuck-execution-timeout` (5 minutes by default). It writes one audit event and
  is never retried automatically, because a refund must not run twice. Migration V4.
- **Redis Cluster:** keys use hash tags, so every Lua call stays in one slot.
- **Sliding window:** new opt-in `vetogate.budget.window-mode: sliding` for call limits.
- **CI was red since v0.1.0** on one test (`ApprovalFlowTest` sync-wait): on 2-CPU runners the
  common ForkJoinPool has one thread, and the test blocked it with a long call. Fixed in the test;
  reproduced and verified locally with `-XX:ActiveProcessorCount=2`. All four CI jobs (build,
  helm, opa, demo) pass since `b3aca22`.
- **Atomic budget scopes:** session, agent and user scopes are checked and consumed in one Lua
  call (`vetogate.budget.key-sharding: tenant`, the default). A rejected call touches no counter;
  `BudgetKeyShardingTest` races 200 rejected calls against 19 allowed ones on one agent budget.
- **Separate JWT decoder:** a `JwtDecoder` named `vetogateJwtDecoder` serves Vetogate's endpoints,
  so a host keeps its own decoder.
- **MCP path:** the path follows `spring.ai.mcp.server.modern.mcp-endpoint`.

## Proof

- `./mvnw verify`, run after every item. The last run passed, with these test counts:
  - gateway + starter: 402
  - demo identity provider: 5
  - audit CLI: 6
  - embedded sample: 6
- Angular unit tests: 74, all passing; production build clean.
- **OIDC end to end in Docker** (`compose.yaml` + `compose.oidc.yaml`), driven with Playwright:
  1. "Sign in with SSO".
  2. Sign in at the demo identity provider as `mehmet`.
  3. Back on the approval screen as `mehmet`, with the Audit tab visible.
  4. Reject the injected 5,000 refund.
  5. The demo agent (token from client credentials) reports "Injected refund was blocked and not
     executed".
- **Unattended Docker demo** (`VETOGATE_DEMO_AUTO_DECIDE=true`) exits with code 0:
  - the injection is blocked;
  - the legitimate refund is approved and executed;
  - the loop breaker trips;
  - the audit chain is valid (23 records);
  - the customer's e-mail, phone and IBAN reach the agent masked
    (`o***@example.com`, `+90 *** *** ** 01`, `TR33****1326`).
- Slack, OPA and tenancy are tested against local fakes (a fake Slack API and a fake OPA server)
  and Testcontainers. No Slack workspace or OPA binary was used.

## Package cycles removed (follow-up)

The ArchUnit rule `slicesShouldBeFreeOfCycles` is now on. The cycles were broken without changing
behavior:

- `AuditEntry.fromApproval` moved to `approval.ApprovalAuditEntries.from`, so audit no longer
  depends on approval.
- `ApprovalService.create` takes the tool, upstream and upstream tool names instead of
  `UpstreamToolCatalog.Entry`, so approval no longer depends on catalog.
- `TenancyProperties` implements `security.TenantClaims` and `budget.TenantBudgetLimits`;
  `UiProperties` implements `security.UiSecuritySettings`. Security and budget read those
  interfaces, so they no longer depend on tenancy or ui.

The same round turned OTLP metrics export off by default (`management.otlp.metrics.export.enabled`);
before, the gateway tried to push metrics to `localhost:4318` every minute without the `otel`
profile.

## Helm and OPA checked with the real tools (follow-up)

Run with the official Docker images `alpine/helm` (Helm 4.3.3) and `openpolicyagent/opa` (1.23.3):

- `helm lint --strict` passes with the CI values. Without values the chart stops with clear
  "required" messages.
- `helm template` renders. The gateway was then run as the chart's pod would run it: the rendered
  environment, read-only root file system, non-root user, `java -jar /app/gateway.jar` and the
  policy ConfigMap file. It started and the probe path `/api/ui/config` answered 200.
- That run found a bug: Spring Boot lower-cases map keys taken from environment variable names,
  so the chart's `VETOGATE_SLACK_APPROVERS_U024BE7LH` became `u024be7lh`, and a signed Slack click
  from `U024BE7LH` was refused as "unmapped user". The chart now passes the mapping as
  `SPRING_APPLICATION_JSON`; the same click now resolves to approver `mehmet`.
- The example Rego policy passes `opa check --strict` and `opa fmt`. Thirteen cases sent to a real
  OPA server over the REST Data API give the same effect, risk and rule as the YAML engine. One
  case differed (refund without `amount`: same deny, but no rule ID); the policy was fixed and
  `vetogate_test.rego` (7 tests) now guards it in CI.
- The unattended Docker demo with `VETOGATE_POLICY_ENGINE=opa` against that policy exits 0 with the
  same outcome as the YAML engine; decisions carry the policy version `opa:2026-12-17.1`.

## Known gaps

- **Helm chart** was tested on a local kind cluster only (`deploy/helm/kind/README.md`), not on a
  managed Kubernetes service.
- **Tracing:** trace context is read and passed on (HTTP headers and `_meta`) only when tracing
  export is on (`otel` profile). When the agent sends its trace only in `_meta`, the HTTP server
  span stays in a separate trace (the tool-call span and its children join the agent's trace).
- **Budgets:** with the default `key-sharding: tenant`, all budget traffic of one tenant goes to
  one Redis Cluster shard. `key-sharding: scope` spreads it, but then scopes are checked in
  separate scripts with rollback (not atomic across scopes).
- **OIDC:** session renewal needs the IdP session to be open (`prompt=none`); there are no
  refresh tokens.
- **Tenancy:** multi-tenant mode isolates logically (shared process, database and Redis); for
  physical isolation run one Helm release per tenant (ADR-013, chart README).
