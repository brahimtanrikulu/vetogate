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

## Known gaps

- **Helm chart** is not yet linted or rendered on this machine (Helm is not installed here). CI
  runs `helm lint --strict` and `helm template` on GitHub's runner.
- **Example Rego policy** has not been run against a real OPA binary.
- **Tracing:** trace context is not passed on to upstream MCP servers.
- **Budgets:** with Redis Cluster hash tags, session, agent and user scopes are checked in separate
  script calls. When a later scope rejects, the earlier scopes are rolled back, so one rejected
  call is not atomic across all three scopes. The concurrent load test still stops exactly at the
  limit.
- **OIDC:** no silent token refresh and no identity provider logout yet.
- **Tenancy:** isolation is logical (shared process, database and Redis).
- **CI:** the GitHub Actions results have not been checked from here (`gh` is not signed in).
