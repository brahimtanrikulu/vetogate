# Phase 0 — Name check

Date: December 17, 2026.

Checks:
- GitHub: results containing the name in the repo name (`api.github.com/search/repositories?q=NAME+in:name`).
- Maven Central: `search.maven.org` text search.
- npm: `npm view`.
- Domain: DNS NS record.
- Product names: web search.

## Result table

| Candidate | GitHub | Maven | npm | Note |
|---|---|---|---|---|
| **Vetogate** | 0 | 0 | empty | **cleanest**. vetogate.com is registered; .dev/.io/.org appear free |
| VetoMCP | 1 | unknown (timeout) | empty | jayclim/VetoMCP (0★). There is an MCP server named "Veto MCP" (jigyasudham) |
| QuorumGate | 5 | 0 | empty | LLM gateways and a HITL quorum approval tool (cocvn157). **Conflicts** |
| LedgerGate | 17 | 0 | empty | yuanweize/ledgergate-erpnext: MCP, agents and approved execution. **Conflicts** |
| Countersign | 306 | 0 | taken | Agent approval panel (Gord1y), @countersign/mcp, IETF draft. **Conflicts** |
| DualKey | 34 | 0 | empty | wadeKeith/dualkey-agent: approval, policy, signed receipts, MCP. **Conflicts** |

## Vetogate risk

The "Veto" root is used in this space:
- [PlawIO/veto](https://github.com/PlawIO/veto): Python, agent tool-call guardrail, YAML
  rules, approval queue. Close as a concept but it is a Python library, not a gateway.
- MCP servers named "Veto MCP" and "withveto" (ticklayer).

There is no exact use of the name Vetogate. The similarity is moderate, and being Java + a gateway
is distinguishing. GroupId suggestion: `dev.vetogate` (if vetogate.dev is acquired) or
`io.github.<user>`.

Sources:
- [PlawIO/veto](https://github.com/PlawIO/veto)
- [Veto MCP](https://glama.ai/mcp/servers/jigyasudham/veto)
- [Countersign IETF draft](https://ftp.kaist.ac.kr/ietf/draft-kumaresan-counter-sign-00.html)
- [@countersign/mcp](https://socket.dev/npm/package/@countersign/mcp/diff/0.2.1)

## Decision

**Vetogate** (December 17, 2026, chosen by the user).

- groupId: `dev.vetogate`, root package: `dev.vetogate`.
- The GitHub repo name and groupId are not final until the domain is acquired.
  Using the `dev.vetogate` groupId on Maven Central requires domain verification.
  If the domain is not acquired, `io.github.<user>` is used.
