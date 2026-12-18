# Changelog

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
