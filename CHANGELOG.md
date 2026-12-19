# Changelog

## 0.3.2 — open-source release (19 December 2026)

The repository is now public under the Apache License 2.0.

### Added
- Container images on GitHub Container Registry for every version tag (`gateway`, `demo-payments`,
  `demo-agent`, `demo-idp`; linux/amd64 and linux/arm64) and `compose.ghcr.yaml` to run the demo
  without building.
- Project page on GitHub Pages (`site/`), with search and social sharing metadata.
- Apache License 2.0 (`LICENSE`, `NOTICE`, license and SCM data in the POM).
- `CONTRIBUTING.md`, `SECURITY.md` (private vulnerability reporting), issue and pull request
  templates.

### Changed
- README: badges, current status per release, contributing, security and license sections.
- Docs describe the work without tool-authorship notes; the raw research output is removed.
- The Docker build stage runs on the builder's own platform, so multi-platform image builds do not
  run Maven under emulation.

## 0.3.1 — demo tools module (19 December 2026)

### Changed
- `vetogate-fake-db` and `vetogate-fake-payments` are merged into one `vetogate-demo-tools` module
  (packages `dev.vetogate.demotools.customers` and `.payments`). One jar runs either server:
  `java -jar vetogate-demo-tools-exec.jar customers|payments`. The compose service and image are
  now `demo-payments` (`vetogate/demo-payments:dev`); the gateway image ships `/app/demo-tools.jar`.

## 0.3.0 — plain-language approvals (19 December 2026)

### Changed
- **Plain-language approval screen.** Requests read as questions ("Refund 5,000.00 to account
  ACC-9?") with labelled facts, the policy rule's description and a countdown. "Waiting" and
  "Decided" tabs replace the five status filters; list and request sit side by side on wide screens
  and one at a time on phones. Rejecting offers ready-made reasons. Technical IDs and raw arguments
  moved under "Technical details".
- **Sign-in and account.** The login page offers the company account (OIDC) or, in demo mode only,
  a demo person picker without passwords. Pasting a raw JWT is gone. An account menu shows who is
  signed in, what they may do, the workspace and when the session ends. A person who is already
  signed in skips the login page.
- **Audit log filters.** Time-range chips (last hour, 24 hours, 7 days, custom), a "What happened"
  list grouped into tool calls, approvals and system events with plain labels, active filters shown
  as removable chips, and "Show only this request/tool" from any row. Correlation and approval IDs
  moved under "More filters".
- The demo identity provider has its own sign-in page that lists the demo accounts.
- The demo agent keeps one gateway session per customer conversation (`X-Gateway-Session`).

### Added
- `vetogate.approval.display` (and Helm `approvalDisplay`): per-tool sentence template, label,
  approve-button text, labelled fields with money/number format, `untrusted-content` flag, and
  agent display names (ADR-014).
- `GET /api/approvals/display` and `GET /api/approvals/{id}/context` (approve scope): rule
  description and the earlier calls of the same session (tool, time, outcome only), with a flag when
  one of them read outside content.
- Index on `audit_events (session_id, seq)` (migration V5).

### Removed
- Unused `StatusBadge` component and unused global CSS classes.

### Fixed
- An approved request that has not run yet no longer shows "Running now"; it runs when the
  assistant checks back.

## 0.2.0 — post-MVP (19 December 2026)

### Added
- **OIDC sign-in for approvers** (Authorization Code + PKCE, public client). `vetogate.ui.oidc.*`
  settings, `/approvals/callback`, CSP opens only the IdP origin. Local demo identity provider
  `vetogate-demo-idp` (Spring Authorization Server) and `compose.oidc.yaml`; the demo agent can use
  client credentials (ADR-008).
- **Slack approval:** Block Kit message with Approve/Reject for each pending call,
  `POST /api/slack/interactions` with Slack v0 signature check, Slack user → approver mapping,
  `response_url` restricted to Slack (ADR-009).
- **PII masking** of tool results and approval views: e-mail, phone, card (Luhn), IBAN (mod-97),
  Turkish ID (checksum), custom regexes; partial or full; audit keeps the original result hash
  and counts what was masked (ADR-010).
- **OPA adapter:** `vetogate.policy.engine: opa` asks an OPA server over its Data API; fails
  closed; example Rego in `docs/examples/opa/` (ADR-011).
- **Tracing:** Micrometer observations for each tool call and its steps; OTLP export in the
  gateway's `otel` profile; trace ID in logs (ADR-012).
- **Helm chart** in `deploy/helm/vetogate` (existing PostgreSQL/Redis, secrets by reference,
  hardened pod security, optional ingress, HPA, PDB, NetworkPolicy); linted in CI.
- **Multi-tenant mode:** tenant from a JWT claim; per-tenant policy, upstreams and budgets;
  approvals and audit views isolated per tenant; one global audit chain (ADR-013).

### Changed
- Approved calls stuck in `RUNNING` become `UNKNOWN` after `vetogate.approval.stuck-execution-timeout`
  (default 5m) and are never retried automatically; the screen warns the approver.
- Redis keys use hash tags so every script call stays in one slot (Redis Cluster); new
  `vetogate.budget.window-mode: sliding`.
- A `JwtDecoder` bean named `vetogateJwtDecoder` is used for Vetogate's endpoints, leaving the
  host's own decoder alone.
- The MCP path follows `spring.ai.mcp.server.modern.mcp-endpoint` instead of a hard-coded `/mcp`.
- Package cycles inside the starter are removed; ArchUnit now enforces it.
- OTLP metrics export is off unless the `otel` profile is active.
- Trace context (`traceparent`, `tracestate`, B3; never baggage) is passed on to HTTP upstreams
  when tracing export is on, so upstream spans join the agent's trace. The W3C keys also go in
  the request `_meta` (MCP 2026-07-28, SEP-414), so stdio upstreams join the trace too. A
  `traceparent` the agent sends in `_meta` is continued as the parent of the tool-call span.
- Approval screen: an expired SSO session is renewed once with `prompt=none`; "Sign out" also ends
  the IdP session (RP-initiated logout). The demo IdP allows the post-logout redirect and answers
  `login_required` to silent requests.
- Demo agent: with client-credentials tokens (OIDC demo, kind) the circuit reset and audit steps
  are skipped with an explanation instead of failing with HTTP 401; they need admin and auditor
  tokens.
- Budget scopes (session, agent, user) are now checked and consumed in one atomic Redis script:
  a rejected call no longer consumes and rolls back other scopes. New
  `vetogate.budget.key-sharding` (`tenant` default: one Redis Cluster slot per tenant; `scope`:
  the earlier one slot per scope with rollback). Budget key names change, so counters restart
  once after the upgrade.

### Fixed
- Container images: `USER` is now numeric (`10001:10001`) and the Helm chart sets `runAsUser` and
  `runAsGroup`. Before, Kubernetes refused to start the pods (`runAsNonRoot` cannot be verified
  for a named user). Found by installing the chart on a local kind cluster (`deploy/helm/kind/`).
- Helm chart: Slack approver IDs lost their case (`U024BE7LH` became `u024be7lh`), so every Slack
  click was refused. The mapping is now passed as `SPRING_APPLICATION_JSON`.
- Example Rego policy: a refund without a numeric `amount` now reports rule `high-value-refund`,
  like the YAML engine; `vetogate_test.rego` and a CI job check the example.
- Database migrations V3 (tenant column) and V4 (unknown execution state) run automatically.

## 0.1.0 — first MVP (18 December 2026)

The first complete version of Vetogate: an MCP security and human-approval gateway for AI
agents, as a standalone application and as an embeddable Spring Boot starter. Not yet suitable for
production use.

### Gateway
- **Unified catalog** over several MCP servers, HTTP and stdio (`payments.get_balance`), MCP spec
  2026-07-28 via MCP Java SDK 2.2.
- **Identity:** agent and on-behalf-of user from a JWT, gateway session and correlation IDs; a
  request without a token gets 401.
- **Policy:** YAML rules, deny by default, glob tool matching, parameter conditions
  (`amount > 1000 → HIGH`), SSRF host allow-list. **Schema pinning** blocks a tool whose
  definition changes silently (rug pull).
- **Human approval:** durable PostgreSQL state machine (PENDING → APPROVED / REJECTED / EXPIRED),
  separation of duties, fail-closed expiry, exactly-once execution with the recorded arguments,
  survives restarts. Approval and audit screens (Angular) are embedded in the jar.
- **Budgets and loop breaker** in Redis per session, agent and user; calls are rejected when Redis
  is down (configurable).
- **Hash-chained audit log** with a verify API, periodic (optionally HMAC-signed) checkpoints and an
  independent CLI verifier with no Spring or gateway code.

### Embedding
- `vetogate-spring-boot-starter`: one dependency turns an existing Spring Boot service into a
  gateway. Vetogate claims only its own URLs, runs its own migrations with its own history table and
  ships its defaults at the lowest precedence (ADR-007). `vetogate-sample-embedded` proves it.

### Demo and quality
- `docker compose up --build` runs the whole demo, including a prompt-injection scenario that a
  human rejects on the approval screen; an unattended mode exits non-zero on any deviation.
- Testcontainers integration tests, ArchUnit architecture rules, GitHub Actions workflow.

### Known limits
- PostgreSQL only; Redis Cluster unsupported; fixed-window budgets.
- The approval screen has no OIDC/PKCE login yet (developer login or pasted token).
- When embedded, Vetogate shares the host's `DataSource`, Redis connection and `JwtDecoder`.
- The demo agent is scripted; no real model is called.

See `docs/phase-0/` … `docs/phase-7/` for each phase's result and known gaps.
