# ADR-007: Embeddable Spring Boot starter

Status: Accepted, 18 December 2026.

## Context

Phase 7 asks for an embeddable **Spring Boot starter**. Up to Phase 6 all gateway code lives in
the `vetogate-gateway` application module, wired by component scanning from `GatewayApplication`.
A team that already runs a Spring Boot service should be able to add one dependency and get the
same gateway (MCP endpoint, policy, approvals, budgets, audit, approval screen) inside that
service, without its own beans, security rules, database migrations or configuration being taken
over.

Three meanings of "starter" were considered:
- **A. The gateway as a library** that any Spring Boot application can host.
- **B. A client starter for agents** that routes an agent's MCP client through Vetogate and polls
  pending approvals. Useful, but it lives inside the agent, which is exactly what the README says
  is not enough on its own.
- **C. An in-process guard for MCP servers.** Same objection as B, and it duplicates the gateway.

**A** is chosen. B can follow later as a convenience for Spring AI agents.

## Decisions

**1. One new module, `vetogate-spring-boot-starter`, holds all gateway code.**
- The packages stay `dev.vetogate.gateway.*`, so the move is mechanical (`git mv`).
- One module instead of the usual `-autoconfigure` + `-starter` pair: there is a single consumer
  surface and no optional integrations yet. It can be split later without breaking users.
- `vetogate-gateway` becomes a thin application: `GatewayApplication`, its profiles and the dev
  policy. All integration tests stay there and test the starter through the application.

**2. Auto-configuration, no component scanning.**
- `VetogateAutoConfiguration` imports every configuration and component class explicitly and
  enables the configuration properties records explicitly. It is listed in
  `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
- It runs **before** Spring AI's `McpServerModernAutoConfiguration` (whose tool repository is
  `@ConditionalOnMissingBean`), Spring Boot's `ServletWebSecurityAutoConfiguration` and
  `OAuth2ResourceServerAutoConfiguration` (whose `JwtDecoder` is `@ConditionalOnMissingBean`).
- `GatewayApplication` uses `@SpringBootConfiguration` + `@EnableAutoConfiguration` without
  `@ComponentScan`, so the gateway application gets its beans exactly the way a host does.
- An ArchUnit rule checks that every Spring stereotype class in `dev.vetogate.gateway` is listed
  in the auto-configuration, so a new component cannot be forgotten.
- `vetogate.enabled=false` switches the whole auto-configuration off.

**3. Vetogate only claims its own URLs.**
- Every Vetogate security filter chain has a `securityMatcher`: `/mcp/**`, `/api/approvals/**`,
  `/api/circuits/**`, `/api/audit/**`, `/api/ui/config`, `/api/dev/token`, `/approvals/**`.
  Until now the last chain matched any request. Requests outside these paths are left to the
  host's own chains.
- The host must not define its own `JwtDecoder` bean for other purposes; Vetogate's agent token
  validation uses the application's `JwtDecoder`. Documented as a known limit.

**4. Own migrations, own history table.**
- SQL migrations move from `db/migration` to `db/vetogate` and are run by Vetogate's own Flyway
  instance (`flyway-core`, not Spring Boot's Flyway auto-configuration) with history table
  `vetogate_schema_history`. A host that uses Spring Boot's Flyway keeps its own migrations and
  history untouched.
- The migrator runs before any Vetogate repository is used.
- Consequence: an existing pre-release database must be recreated (the history table changes
  name). There are no production installations, so no upgrade path is provided.

**5. Defaults ship with the starter at the lowest precedence.**
- The `vetogate.*` defaults that lived in the application's `application.yml` (TTLs, budget
  limits, loop breaker, audit failure mode, approval screen base URL) and the Spring AI MCP server
  settings Vetogate needs (`protocol: MODERN`, `tool-callback-converter: false`, server name) are
  added by an `EnvironmentPostProcessor` as the last property source. Any value in the host's
  configuration wins.
- Settings without a safe default stay mandatory and still stop startup when missing
  (`RequiredSettings`): request-state secret, policy location, token verification.

**6. The host shares its infrastructure.**
- Vetogate uses the host's primary `DataSource` (PostgreSQL only) and its Redis connection.
- `@EnableScheduling` is part of the auto-configuration (approval expiry, audit checkpoints), so
  it is switched on for the host too.

## Consequences

- A new sample module, `vetogate-sample-embedded`, is a separate Spring Boot application with
  its own endpoint and security chain. It depends only on the starter, and its test proves both
  sides work in one process: its own endpoint, Vetogate's `/mcp` (401 without a token, catalog
  with a token), and both history tables.
- The package cycles noted in Phase 6 stay; they are internal to the starter and do not affect
  its users.
- Publishing the starter to Maven Central needs the user's approval (Phase 7 rules).
