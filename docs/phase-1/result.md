# Phase 1 — Result

Date: 17 December 2026. Status: **done.**

## "Done" criteria

| Criterion | Evidence |
|---|---|
| The sample agent sees and calls the tools of two servers in a single catalog | `GatewayFederationTest.Catalog`, `.Calls`; `vetogate-demo-agent` was run by hand |
| A request without identity gets 401 | `GatewayFederationTest.Identity.requestWithoutTokenIsRejected` |

`./mvnw test`: 23 tests, 0 failures (JDK 25.0.5).

## What was built

- **Multiple upstreams.** Each upstream is defined either with `url` (Streamable HTTP) or with
  `command` + `args` (stdio). The upstream name is the catalog namespace and cannot contain a dot,
  so the tools of two upstreams do not collide. The gateway does not start on a wrong configuration.
- **Merged catalog.** For example `payments.get_balance`, `db.read_customer`. Upstream lists are
  cached for 30 s (`vetogate.catalog.ttl`). A tool that does not follow the MCP tool name rules,
  or that is duplicated, is removed from the catalog. An unreachable upstream temporarily drops out
  of the catalog and the others keep working.
- **`server/discover`.** Spring AI's modern server provides it; verified by a test.
- **Agent identity (ADR-003).** Spring Security resource server. The agent claim in the JWT
  (default `sub`) is required; `on_behalf_of` is optional. Signature, expiry and `aud` are
  verified. Claim names can be changed with `vetogate.security.claims.*`.
- **Session.** The JWT `sid` claim; if absent, the `X-Gateway-Session` header; if that is absent
  too, a new UUID. The value used is returned in the response. A malformed session ID gets 400.
- **Correlation ID.** The gateway generates it for every HTTP request and does not trust a value
  from the client. It appears in the response, in logs (`correlation_id`) and in the HTTP upstream
  request as `X-Correlation-Id`.
- **Carrying identity along the call path.** HTTP request → `CallerContext` → MCP
  `McpTransportContext` → `GatewayToolRepository` → `ScopedValue` → upstream client.
  An MCP request without identity is rejected on the catalog and call paths (fail-closed).
- **Mandatory settings.** The gateway does not start without `request-state-secret` (at least
  32 bytes) and a JWT verifier. The Phase 0 warning about a random key per process is closed.
- **Upstream errors.** A connection or timeout error is returned to the agent as an `isError`
  result and no internal detail leaks. The upstream's own protocol error is passed through as is.
- **New modules.** `vetogate-fake-db` (HTTP or stdio) and `vetogate-demo-agent`.

## Findings

- **Spring AI 2.1's modern stdio server does not keep the JVM alive.** The reader thread is a
  daemon; when `main` ends, the process exits and the first request goes unanswered. The fake
  server uses `spring.main.keep-alive=true`. For shutdown, the process watches the process that
  started it; it was verified that no orphan process remains even when the gateway is killed.
- **In a stdio server, stdout is for JSON-RPC only.** Given an empty pattern, Logback writes the
  error line to stdout and corrupts the stream. The correct setting is
  `logging.threshold.console=off`.
- **The MCP SDK version is not managed in the Spring AI BOM**; it comes in transitively.
  `mcp-sdk.version=2.2.0` was added to the parent POM (same as Spring AI 2.1.0).
- **`java` on PATH is 17 on this machine.** The stdio command in the `dev` profile therefore uses
  `${java.home}/bin/java`.

## Known gaps and items left for later phases

- **The catalog is the same for everyone.** There is no per-agent tool filtering; it comes with
  the Phase 2 policy.
- **No identity goes to the upstream.** The agent's token is deliberately not forwarded. For
  upstream authorization, token exchange (RFC 8693) or a per-upstream service identity is planned
  for a later phase.
- **No MCP authorization discovery.** The 401 response returns `WWW-Authenticate: Bearer` but has
  no `resource_metadata` (RFC 9728, Protected Resource Metadata). It is needed for the automatic
  OAuth flow of clients such as Claude Desktop.
- **An agent that does not carry a session gets a new session on every request.** As anticipated
  in ADR-003; that is why agent and user limits will be applied separately in Phase 4.
- **No list-change notification.** If the upstream tool list changes, the gateway sees it at the
  end of the TTL at the latest. Schema pinning (Phase 2) will be built on top of this cache.
- **Modern protocol only.** Legacy protocol (2025-11-25) endpoints are deferred per ADR-001.
- **MCP Inspector was not tried.** Our own sample agent and the tests were used as evidence.
- **Request body limit** is the Spring AI default (16 MB). A narrower limit should be considered
  in Phase 2.
