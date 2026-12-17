# Phase 0 — Spike result

Date: December 17, 2026. Status: **successful.**

## What was proven

The agent (a modern MCP client) connects to the gateway (an MCP 2026-07-28 server). The gateway
forwards the call to a fake payments server (MCP 2026-07-28). The chain works
end to end over real HTTP.

`ProxySpikeTest` (3/3 passed):
- `agentSeesUpstreamToolsUnderNamespace`: `payments.get_balance` and
  `payments.refund_payment` appear in the catalog.
- `toolCallIsForwardedEndToEnd`: `payments.get_balance(ACC-1)` returns the real
  result from upstream.
- `unknownToolIsNotForwarded`: a tool not in the catalog does not go to upstream.

To run (JDK 25):
`./mvnw test` (`.\mvnw.cmd test` in PowerShell)

## Architecture finding (foundation of Phase 1)

- Spring AI 2.1's modern server gets tools through a `McpSyncToolRepository`.
  The default in-memory repository is defined with `@ConditionalOnMissingBean`.
- The gateway provides its own repository ([GatewayToolRepository](../../vetogate-gateway/src/main/java/dev/vetogate/gateway/catalog/GatewayToolRepository.java))
  as a bean:
  - `list(ctx, cursor)`: produces a catalog specific to each caller (`McpRequestContext` carries
    the identity information).
  - `find(ctx, name)` and the handler: the **single point** all calls pass through. The policy, approval,
    budget and audit steps will hook in here.
- The upstream call is made with `callOnce()` and the result returns as `CallToolOutcome`.
  `inputResponses` and `requestState` are forwarded too, so the upstream's multi-round-trip (MRTR)
  requests can pass through the gateway.
- Warning from the Spring AI docs: do not re-publish the tools of modern connections with
  `expose-mcp-client-tools=true`. Tools must be resolved on behalf of the caller on every request.
  The gateway does exactly this.

## Known gaps and items left for Phase 1

- Upstream clients are shared and identity-less. The caller's identity
  must be carried with `transportContextProvider` (ADR-003).
- `find` re-fetches the tool list from upstream on every call. A cache and TTL
  are needed. This cache will also be the foundation for schema pinning.
- **The `HmacRequestStateCodec` key is generated randomly per process.** On restart
  and in multi-instance operation, the MRTR state breaks.
  It must be provided through `spring.ai.mcp.server.modern.request-state-secret` as an environment variable.
- Only the modern protocol was tried. The second endpoint for the legacy protocol (2025-11-25)
  was postponed per ADR-001.
- STDIO upstream was not tried (Phase 1).
- The MCP SDK version comes from the Spring AI BOM: **2.2.0** (not 2.2.1). The BOM was followed.
