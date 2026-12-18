# Phase 7 — Result: embeddable starter and release preparation

Date: 18 December 2026. Status: **starter done; `v0.1.0` tagged; GitHub release page not created yet**.
Gemini 4 Neon wrote the code. Claude wrote ADR-007, the task briefs and the docs, moved the files,
built, tested and reviewed the work. Testing found three defects, all fixed through feedback:
- once Vetogate's chains matched only Vetogate's paths, the standalone gateway no longer protected
  any other path (`POST /api/dev/token` with dev login off returned 404 instead of 401). The
  gateway application now adds its own fail-closed fallback chain, as any host would;
- that fallback chain then also caught the servlet container's ERROR dispatch, so a 400 from
  `CallerContextFilter` became 403. The chain now permits ERROR dispatches only;
- two ArchUnit rules needed to exclude the application's own classes.

Design: [ADR-007](../adr/ADR-007-embeddable-starter.md).

## What was built

| Item | Where |
|---|---|
| All gateway code moved into a library module (packages unchanged) | `vetogate-spring-boot-starter` |
| Auto-configuration that imports every component explicitly; runs before Spring AI's MCP server and Spring Boot's security auto-configurations; `vetogate.enabled=false` switches it off | `VetogateAutoConfiguration` |
| Defaults at the lowest precedence | `vetogate-defaults.yml` + `VetogateDefaultsEnvironmentPostProcessor` |
| Own Flyway instance, migrations in `db/vetogate`, history table `vetogate_schema_history` | `VetogateSchemaMigrator` |
| Security chains limited to Vetogate's paths | `SecurityConfig.gatewaySecurity` |
| Thin standalone application without component scanning, plus a deny-everything-else chain | `vetogate-gateway` (`GatewayApplication`, `GatewayFallbackSecurity`) |
| A separate host application (an order service with its own endpoint, security chain and Flyway migrations) that adds only the starter | `vetogate-sample-embedded` |
| ArchUnit rule: every Spring component in the starter is listed in the auto-configuration | `ArchitectureTest` |
| Release notes | `CHANGELOG.md` |

## "Done" criteria

| Criterion | Evidence |
|---|---|
| The starter works in a separate sample project | `EmbeddedStarterTest` (Testcontainers): the host's `GET /orders/1` answers 200 without a token and `/orders/999` 404; `/mcp` without a token is 401; an agent token lists `payments.get_balance` and `gateway.check_approval` and the call succeeds; both `flyway_schema_history` (host) and `vetogate_schema_history` (Vetogate) exist with the `orders`, approval and audit tables; `/approvals/` serves the screen |
| The release is published | **Partly.** With the user's approval the version was set to `0.1.0` and the tag `v0.1.0` was pushed; `CHANGELOG.md` holds the release notes. The GitHub release page is not created because `gh` is not logged in on this machine; it can be created from the tag in the web UI |

`./mvnw clean verify`: 211 gateway, 6 CLI, 6 sample and 52 UI tests, 0 failures.
The Docker demo, unattended, still exits 0; the gateway log shows
`Vetogate schema migration complete: table=vetogate_schema_history migrations_executed=2`.

## Known gaps

- **A database created before this phase must be recreated.** Its migrations are recorded in
  `flyway_schema_history`, so Vetogate's own Flyway tries to create the tables again and fails.
  For the dev compose stack: `docker compose -f vetogate-gateway/compose.yaml down -v`.
- Embedded Vetogate uses the host's `JwtDecoder`; a host that needs a different decoder for its own
  endpoints cannot have both yet.
- The `/mcp` path in the security matcher is fixed; a customised Spring AI endpoint path is not
  followed.
- Not published to Maven Central (needs approval). Post-MVP items (Slack approval, PII masking, OPA,
  OpenTelemetry, Helm, multi-tenant) are not started.
