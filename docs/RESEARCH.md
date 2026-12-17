# AgentGate4J — idea research

Date: December 17, 2026. Method: Gemini deep research (`agy`, gemini-4-hydrogen-high;
raw output: [research-gemini-raw.md](research-gemini-raw.md)) and Claude web scan.
Claims that affect the plan were cross-checked against both sources. Claims that rest on a
single source are marked **(unverified)**.

## 1. Verdict

| Question | Answer |
|---|---|
| As a portfolio/CV project | **Makes sense** |
| As a general OSS MCP gateway product | **No**, the space is crowded |
| As a narrow niche product | **Maybe**: JVM, self-hosted, HITL + verifiable audit |
| The name "AgentGate4J" | **Must change** |

Rationale: The idea itself is not new, but its value lies in engineering depth, not novelty.
The project can demonstrate:

- a persistent approval state machine,
- fail-closed behavior,
- separation of duties,
- verifiable audit,
- behavior proven with Testcontainers.

In enterprise Java and fintech interviews, each of these is a real decision worth discussing.

The only open space as a product: there is no OSI-licensed, self-hosted MCP gateway that fits
the JVM ecosystem and focuses on human approval and verifiable audit. The closest competitors
are either closed (Mintive, TrueFoundry) or ELv2-licensed and written in TypeScript (Peta).

## 2. Competitors (short list)

General MCP gateways (no HITL approval state machine):

- **agentgateway**: Linux Foundation, Rust, ~6.9k★, has policy and rate limiting.
  [agentgateway.dev](https://agentgateway.dev/)
- **IBM ContextForge**: Python, Apache-2.0, 40+ plugins, has audit.
  [GitHub](https://github.com/IBM/mcp-context-forge),
  [plugins](https://ibm.github.io/mcp-context-forge/using/plugins/plugins/)
- **Docker MCP Gateway**: Go, MIT. Has Cedar policy and in-session approval (unverified).
  [GitHub](https://github.com/docker/mcp-gateway)
- **Microsoft MCP Gateway**: C#, Entra RBAC. [GitHub](https://github.com/microsoft/mcp-gateway)
- **Kong** (Enterprise), **Portkey**, **Obot**, **Pomerium**, **Lasso**, **Cloudflare**
  (details: raw output).

Those with human-in-the-loop (HITL) approval, i.e. direct competitors:

- **TrueFoundry**: commercial. Approval rules work on `destructiveHint` and arguments,
  approvals are time-limited. [Docs](https://www.truefoundry.com/docs/ai-gateway/mcp/mcp-tool-approval)
- **Permit MCP Gateway**: HITL only in the Enterprise plan.
  [Docs](https://docs.permit.io/permit-mcp-gateway/human-in-the-loop)
- **Mintive** (formerly MintMCP, October 2026): commercial, claims approval and "tamper-proof audit".
  [Announcement](https://www.mintmcp.com/blog/meet-mintive)
- **Peta**: TypeScript, ELv2 license (not OSI), Slack/Teams approval (unverified).
  [GitHub](https://github.com/dunialabs/peta-core)
- **arbit**: Rust, MIT. Has an approval REST API and audit. [docs.rs](https://docs.rs/crate/arbit/0.17.0)
- **Bifrost**: Go, has approval and audit.
  [DEV post](https://dev.to/kuldeep_paul/controlling-mcp-tool-execution-a-gateway-level-approach-with-bifrost-5905)

## 3. The claim "Java only has simple proxies"

**True.** All Java/Spring MCP gateways found are at an early stage. None has a HITL
state machine or a hash-chained audit:

- `ashishgituser/springboot-mcp-gateway` (~1★) and the Maven Central
  [mcp-gateway-spring-boot-starter](https://central.sonatype.com/artifact/io.github.ashishgituser/mcp-gateway-spring-boot-starter):
  rules and quotas by tool name.
- `oalles/springai-mcp-gateway` (~15★): OAuth 2.1 reference/tutorial project.
- [Nexus](https://github.com/moneshvenkul/Nexus): Spring Boot skeleton, partly TODO.
- `hudy93/mcp-gateway`: routing and circuit breaker.
- [datacline/secure-mcp-gateway](https://github.com/datacline/secure-mcp-gateway):
  sources conflict on whether it is Java or Python.

Exception: the WSO2 API platform (Java-based) can govern write-capable MCP tools.
However, this is not a separate MCP gateway; it is a feature of a large API platform.
[WSO2](https://wso2.com/api-platform/learn/govern-write-capable-mcp-tools-at-the-gateway-in-wso2-api-platform)

## 4. Name risk

The name "AgentGate" is used by these projects:

- `monteslu/agentgate` / agentgate.org: HITL write approval and an MCP server.
  [listing](https://openclawlaunch.com/skills/agentgate)
- [`iamdainwi/AgentGate`](https://github.com/iamdainwi/AgentGate): MCP policy, rate limiting,
  redaction and audit. Nearly the same idea.
- amitpaz1 AgentGate and agentkitai AgentGate (HITL approval libraries), agentgatelabs.com.
- Also, the Linux Foundation's **agentgateway** project has a very similar name.

"AgentGate4J" does not exist on Maven Central, but the risk of confusion in search results
and branding is high. A new name will be chosen in Phase 0. Candidates: VetoMCP, QuorumGate, LedgerGate.

## 5. MCP specification

The current stable version is **2026-07-28**.
[changelog](https://modelcontextprotocol.io/specification/2026-07-28/changelog),
[blog](https://blog.modelcontextprotocol.io/posts/2026-07-28/)

- The `initialize` handshake and the `Mcp-Session-Id` header were **removed**. They were replaced by
  `server/discover`. Each request carries its own version and capability information in `_meta`.
- **Tasks** moved out of the main specification and became an extension (`io.modelcontextprotocol/tasks`).
  Tasks has its own principal-binding rules (unverified).
- **Sampling, Roots and Logging are deprecated.** Earliest removal date is ~July 2027.
- Elicitation (form and URL mode) moved to the multi-round-trip request model (MRTR, `input_required`)
  (unverified).
- Tool annotations (`destructiveHint`, `readOnlyHint`, ...) are only hints.
  Those coming from an untrusted server must not be relied on.

Implications for the gateway:

1. **The gateway must define the session concept itself**, because the protocol no longer has sessions.
   Session = agent/user identity in the JWT + correlation ID. "Per-session limits"
   are enforced against this definition.
2. **Connection while waiting for approval:** An HTTP connection held open for hours is wrong,
   because the load balancer times out and it conflicts with the stateless model.
   - Primary path: the call is recorded as PENDING, and the client gets a Tasks handle or an
     `input_required` / approval link.
   - Fallback path (legacy client): wait synchronously for at most ~60 s, then EXPIRED
     when the time runs out (fail-closed).
3. Sampling proxy is out of scope.

## 6. Java stack

- **Java 25 LTS**: GA since September 2025.
- **Spring Boot 4.0**: OSS support ends on **December 31, 2026**.
  [HeroDevs](https://www.herodevs.com/blog-posts/spring-boot-4-0-end-of-life)
  → start with **4.2**. The release date of 4.2 (November 2026) rests on a single source
  (unverified); it will be checked on spring.io in Phase 0.
- **Spring AI 2.0 GA** (June 2026) comes with Boot 4 and MCP Java SDK 2.0.
  [blog](https://spring.io/blog/2026/06/12/spring-ai-2-0-0-GA-available-now/)
  Spring-specific MCP transports were moved out of the SDK into Spring AI.
- **Spring AI 2.1**: requires MCP Java SDK 2.2+ for the 2026-07-28 specification.
  [MCP docs](https://docs.spring.io/spring-ai/reference/2.1/api/mcp/mcp-overview.html)
- **Spring AI 2.1 Tool Call Confirmation** (`ToolCallConfirmationPolicy`,
  `requiresConfirmation`) brought human approval.
  [docs](https://docs.spring.io/spring-ai/reference/2.1/api/tools/tool-call-confirmation.html),
  [2.1.0-RC1](https://spring.io/blog/2026/10/23/spring-ai-2-1-0-RC1-available-now/)
  **But this approval runs inside the agent's own application.** If the agent is compromised
  or an agent outside Spring AI is used (Claude Desktop, Cursor, a Python agent),
  the protection disappears. The gateway, in contrast, enforces from outside the agent. This difference
  should be the main message of the README. Spring AI's policy interface can be taken as a design example.
- Spring AI has no ready-made multi-server MCP gateway.

## 7. Differentiators

1. **Separation of duties and persistent async approval**: state machine kept in Postgres, fail-closed
   expiry, waiting compatible with 2026-07-28.
2. **Verifiable audit**: SHA-256 chain. The policy version and the approver are also recorded.
   The chain is verified with an independent `verify` endpoint or CLI.
3. **Runtime schema pinning**: if the schema or description hash of an upstream tool changes, the call
   is blocked or falls to HIGH approval (rug-pull protection).
4. **Spring-native**: both a standalone gateway and an embeddable Spring Boot starter.

## 8. Scope changes relative to the original idea

Cut:
- Sampling proxy (deprecated).
- LLM token routing and cost tracking (Portkey's territory).
- Terraform + AWS `apply`: costs money. Only `terraform validate` remains.
- Slack and email in the MVP. Replaced by webhook and local Mailpit.
- Policy editor UI in the MVP. YAML/GitOps is enough.

Added:
- Schema pinning.
- SSRF / URL allowlist.
- Local `docker compose` demo.

Week estimates were removed. Phases proceed in dependency order:
[ROADMAP.md](ROADMAP.md).

## 9. Unverified or conflicting claims

- Envoy AI Gateway taking the name "Agent Router" (only Gemini says so).
- The release date of Spring Boot 4.2 (single source).
- `@requireApproval` and Cedar support in Docker MCP Gateway (only Gemini).
- Competitors' star counts (Gemini estimate, volatile).
- Whether ping was removed in version 2026-07-28: sources conflict.
