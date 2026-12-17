# ADR-001: MCP specification version

Status: Accepted, 17 December 2026.

## Context

MCP version 2026-07-28 redesigned the protocol:
- stateless, no `initialize` handshake, no session,
- `server/discover` was added,
- server-to-client input requests are made through MRTR,
- Sampling, Roots and Logging are deprecated.

However, some agents on the market still speak the 2025-11-25 (legacy) protocol.
Spring AI 2.1 and MCP Java SDK 2.2 support both protocols.

## Decision

- **Agent-facing side** (the gateway's server face): the primary protocol is
  **2026-07-28 (`MODERN`)**.
  - Offering a second endpoint for the legacy protocol (Streamable HTTP, 2025-11-25) will be
    tried in the Phase 0 spike.
  - If one application cannot serve both protocols, legacy protocol support moves to Phase 7.
- **Upstream side** (the gateway's client face): the protocol is chosen separately for each
  upstream connection (`protocol: MODERN` or legacy). Spring AI already supports this.
- Deprecated features (Sampling, Roots, Logging) are not proxied.
- Specification types are kept behind an adapter layer. The policy, approval and audit core
  does not depend on MCP SDK types (enforced with ArchUnit in Phase 6).

## Consequences

- If the specification changes, only the adapter layer is affected.
- Legacy clients may not be supported in the first release. This is stated explicitly in the README.
