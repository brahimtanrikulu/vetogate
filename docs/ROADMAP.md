# Vetogate — phased roadmap

(Written under the former working name AgentGate4J.)

Status (19 December 2026): Phases 0–7 are done. Releases: `v0.1.0` (MVP and starter), `v0.2.0` (post-MVP list), `v0.3.0` (plain-language approval UI), `v0.3.1` (demo tools merged into one module), `v0.3.2` (open-source release with container images and a project page). Known gaps found after the post-MVP work are closed (OIDC session renewal and IdP logout, atomic budget scopes, trace context in `_meta`, chart tested on local kind). The repository is public on GitHub since 19 December 2026; Maven Central and announcements are a separate decision. Written on 17 December 2026 before any code; for background and sources: [RESEARCH.md](RESEARCH.md).

## Rules

- No time or week estimates. Phases proceed in dependency order.
- A phase does not close until its "Done" criteria are proven by an **automated test**.
- The security default is **deny-by-default** and **fail-closed**.
- Nothing that costs money: no paid LLM API or cloud `apply`. The demo agent is
  fake (scripted).
- The MCP specification is pinned to version **2026-07-28** (ADR-001).

## Target stack (to be verified in Phase 0)

| Layer | Choice |
|---|---|
| Language | Java 25 LTS, virtual threads |
| Framework | Spring Boot 4.2, Spring Security (JWT) |
| MCP | Spring AI 2.1 + MCP Java SDK 2.2+ |
| Data | PostgreSQL (approvals, policy version, audit), Redis (counters) |
| UI | Angular (approval inbox, audit verification) |
| Test | JUnit 5, Testcontainers, ArchUnit |
| Deployment | Docker Compose. Terraform only `validate` |

## Architecture flow

```
Agent ──MCP──▶ Gateway ──MCP──▶ Upstream MCP servers
               │
               ├ 1 Identity (JWT: agent + user)
               ├ 2 Schema pin check
               ├ 3 Policy → ALLOW / DENY / risk
               ├ 4 HIGH → approval (PENDING)
               ├ 5 Budget / loop breaker
               ├ 6 Forward, get the result
               └ 7 Write to the audit chain
```

---

## Phase 0 — Verification and foundational decisions ✅ (17 December 2026)

Result: name is **Vetogate**, versions pinned, ADR-001..004 written, spike passed 3/3 tests.
Details: [phase-0/](phase-0/), [adr/](adr/). What the spike left for Phase 1:
[spike-result.md](phase-0/spike-result.md#known-gaps-and-items-left-for-phase-1).

Planned scope:
- **Pick a name** (candidates: VetoMCP, QuorumGate, LedgerGate). Check that it is free on
  GitHub, Maven Central, npm and as a domain.
- Pin the versions: Boot 4.2, Spring AI 2.1, MCP SDK. Context7 and
  spring.io are used for checking.
- **Spike:** a minimal proxy that forwards a single tool using the Spring AI MCP client + server
  (Streamable HTTP + stdio upstream).
- ADRs:
  - ADR-001: MCP specification version and backward-compatibility policy.
  - ADR-002: Connection strategy while waiting for approval (Tasks / `input_required` / short sync).
  - ADR-003: Session definition (sessions are gone from the protocol).
  - ADR-004: Why Postgres + Redis.
  - ADR-005: Budget counters and loop breaker (Phase 4).
  - ADR-006: Hash-chained audit log (Phase 5).

**Done:**
- The spike forwards a single `tools/call` request end to end and a test proves it.
- 4 ADRs written.
- Name finalized.

## Phase 1 — Transparent proxy core ✅ (17 December 2026)

Result: two upstreams (HTTP + stdio) in a single catalog, JWT identity, session and correlation
ID working. 23 tests passed; the sample agent was verified by hand. Details and what is left for
Phase 2: [phase-1/result.md](phase-1/result.md).

Planned scope:
- Multi-upstream configuration (YAML).
- Unified tool catalog. Tools are namespaced as `server.tool`, name
  collisions are prevented.
- `server/discover` and `tools/list` merging.
- Two fake MCP servers (merged into `vetogate-demo-tools` in 0.3.1: `customers` and `payments`):
  - `fake-db`: `read_customer`, `delete_customer`
  - `fake-payments`: `get_balance`, `refund_payment`
- Agent identity: JWT (Spring Security), `agent_id` and `on_behalf_of` claims.
- Correlation ID generation.

**Done:**
- The sample agent or MCP Inspector can see and call the tools of both servers in a single catalog.
- A request without identity gets 401.

## Phase 2 — Policy engine and risk classification ✅ (17 December 2026)

Result: YAML policy (deny-by-default, first match wins), risk levels, SSRF allowlist,
schema pinning. 124 tests passed. Details:
[phase-2/result.md](phase-2/result.md).

Planned scope:
- YAML rules:
  - deny-by-default,
  - tool matching with globs (`read_*`),
  - per-agent and per-user permissions,
  - parameter conditions (`amount > 1000 → HIGH`).
- Risk levels:
  - LOW: pass,
  - MEDIUM: log and pass,
  - HIGH: send for approval.
- Tool annotations are used only as hints. YAML always wins.
- **Schema pinning:** the hash of the first-seen tool schema and description is stored.
  If the hash changes, the tool is blocked or downgraded to HIGH.
- SSRF / URL allowlist (for parameters that take URLs).
- The policy is versioned. Every decision carries the policy version it was made with.

**Done:**
- Table-driven tests: allow, deny and risk outcomes verified for every rule.
- A tool whose schema changes is blocked in the test.

## Phase 3 — Human approval (HITL) flow — the heart of the project ✅

**3a ✅ (17 December 2026):** Postgres state machine, `gateway.check_approval`, approval REST
API, webhook. All four "done" criteria are proven by tests.
Details: [phase-3/result-3a.md](phase-3/result-3a.md).
**3b ✅ (18 December 2026):** Angular 22 approval screen (embedded in the gateway jar, `/approvals/`),
CSP, invisible-character warning, developer login, end-to-end approval scenario in the demo agent.
Details: [phase-3/result-3b.md](phase-3/result-3b.md).

Planned scope:
- State machine in Postgres:
  - Transitions: `PENDING → APPROVED | REJECTED | EXPIRED`.
  - Invalid transitions are rejected.
  - Optimistic locking against concurrent approvals.
- **Separation of duties:** the approver cannot be the same as the user who started the request.
- **Fail-closed expiry:** a scheduled job turns PENDING records into EXPIRED.
  An EXPIRED call never reaches the upstream.
- Idempotency key: the same approval is not applied twice.
- Wait strategy (per ADR-002):
  - Tasks extension handle,
  - or `input_required` / approval link,
  - for legacy clients, a synchronous wait of ~60 s at most.
- Angular approval inbox: pending list, request details and parameters,
  approve/reject and reason.
- Webhook notification. Email can be tried locally with Mailpit.

**Done:**
- A pending approval survives a gateway restart and can still be approved.
- A user approving their own request is rejected.
- An expired call never reaches the upstream.
- A test proves the same approval is not applied twice.

## Phase 4 — Budget, rate limit and loop breaker ✅

**18 December 2026:** atomic budget in Redis with a single Lua script (session, agent, user) and
loop breaker, circuit admin API, reject when Redis is down. All three "done" criteria are proven
by tests. Decisions: [ADR-005](adr/ADR-005-budget-and-loop-breaker.md). Details: [phase-4/result.md](phase-4/result.md).

Planned scope:
- Redis counters: number of calls, total duration and the number of tokens
  declared by the agent, per session, agent and user.
- **Loop detection:** if the same tool with the same canonical parameter hash is seen
  N times within a window, the circuit opens.
- Circuit state, cooldown and manual reset.
- If Redis is unreachable, the default behavior is fail-closed. This behavior is configurable
  and the decision is written in an ADR.

**Done:**
- The load test cuts off at the limit.
- The loop scenario is stopped at the Nth call.
- Calls are rejected while Redis is down.

## Phase 5 — Hash-chained audit ✅

**18 December 2026:** append-only `audit_events` chain (advisory-lock single writer, `VGA1`
length-prefixed hash), verify API, independent CLI verifier, checkpoints, Angular audit screen.
Both "done" criteria are proven by tests. Decisions: [ADR-006](adr/ADR-006-hash-chained-audit.md).
Details: [phase-5/result.md](phase-5/result.md).

Planned scope:
- Each record contains:
  - who (agent, user),
  - what (tool, parameter summary),
  - decision,
  - policy version,
  - approver,
  - result,
  - time.
- Canonical JSON + SHA-256. Each record carries the hash of the previous record (`prev_hash`).
- Records are appended in order by a single writer (Postgres advisory lock), so the
  chain does not fork under concurrent writes.
- `GET /audit/verify` and an independent CLI verifier.
- Periodic checkpoint: the latest hash, exportable.
- An audit search screen in Angular and a "verify chain" button.

**Done:**
- A record changed by hand in the database is detected by verify and the break point
  is reported.
- The chain stays intact under concurrent load.

## Phase 6 — Demo, tests and docs ✅

**18 December 2026:** prompt-injection demo (poisoned support ticket → HIGH → rejected on the
screen → audit verified), one-command `docker compose up --build` demo with an unattended
`VETOGATE_DEMO_AUTO_DECIDE=true` mode, an end-to-end Testcontainers test of the same scenario,
ArchUnit rules, a GitHub Actions workflow (build + Docker demo) and a demo GIF. `terraform validate`
was dropped: the project has no Terraform. Details: [phase-6/result.md](phase-6/result.md).

Planned scope:
- Testcontainers integration tests (Postgres + Redis + fake upstreams).
- ArchUnit rules: layer boundaries, the policy core does not depend on Spring.
- **Demo scenario:**
  1. A fake agent hit by prompt injection calls `refund_payment(amount=5000)`.
  2. The gateway classifies the call as HIGH and puts it in PENDING.
  3. The approver rejects the call on the screen.
  4. The audit chain is verified.
- A demo that comes up with a single command via `docker compose up`.
- README: an explanation of "why a gateway, why in-agent approval is not enough", an
  architecture diagram, a demo GIF.
- CI: GitHub Actions (build, test, `terraform validate`).

**Done:**
- The demo runs with a single command on a clean machine.
- CI is green.

## Phase 7 — Release and post-MVP ✅

**18 December 2026:** the embeddable starter is done (`vetogate-spring-boot-starter`, proven by the
separate `vetogate-sample-embedded` application; [ADR-007](adr/ADR-007-embeddable-starter.md)).
Version 0.1.0 is tagged `v0.1.0` with release notes in `CHANGELOG.md`. The post-MVP list followed
in `v0.2.0`, the plain-language approval UI in `v0.3.0` and the demo tools module in `v0.3.1`.
Details: [phase-7/result.md](phase-7/result.md).

Planned scope:
- GitHub release and release notes.
- An embeddable **Spring Boot starter** module.
- Post-MVP, in priority order (all done on 18 December 2026, released in `v0.2.0`; see
  [phase-8/result.md](phase-8/result.md)):
  0. OIDC sign-in for approvers ✅ ([ADR-008](adr/ADR-008-oidc-approver-sign-in.md))
  1. Slack approval ✅ ([ADR-009](adr/ADR-009-slack-approval.md))
  2. PII masking ✅ ([ADR-010](adr/ADR-010-pii-masking.md))
  3. OPA adapter ✅ ([ADR-011](adr/ADR-011-opa-adapter.md))
  4. OpenTelemetry trace ✅ ([ADR-012](adr/ADR-012-tracing.md))
  5. Helm chart ✅ (`deploy/helm/vetogate`)
  6. Multi-tenant ✅ ([ADR-013](adr/ADR-013-multi-tenancy.md))

**Publishing** (user decision, 19 December 2026): the repository is public on GitHub with
release pages for the tags, container images on GitHub Container Registry and a project page. Maven Central and announcements (HN, r/java, r/SpringBoot) are
decided separately.

**Done:**
- The release is tagged with release notes (`CHANGELOG.md`).
- The starter works in a separate sample project (`vetogate-sample-embedded`).

---

## Open risks

- The MCP specification is still changing: details of Tasks and elicitation may shift.
  These will be isolated behind the adapter layer.
- The in-agent approval that ships with Spring AI 2.1 raises the question "is a gateway
  needed?". The README answers it ("Isn't in-agent approval enough?").
- Name collision: checked in Phase 0 ([phase-0/name-check.md](phase-0/name-check.md)); recheck the name before any
  announcement.
