# Gemini raw research output

> Source: Antigravity CLI (`agy`), model gemini-4-hydrogen-high, December 17, 2026.
> Raw data: may contain unverified claims. For the verified summary see `RESEARCH.md`.

### 1. Competitors (State at End of 2026)

Below, the existing MCP gateways and agent guardrail proxies are summarized by language, license, GitHub stars, 2026 activity and the 4 requested core features (**Policy**, **HITL Approval**, **Budget/Rate-Limit/Loop Breaker**, **Hash-Chained Audit**).

* **Docker MCP Gateway** — [github.com/docker/mcp-gateway](https://github.com/docker/mcp-gateway)
  * **Language / License / Stars:** Go (1.24+), MIT, ~1.7k stars ([Docker MCP](https://github.com/docker/mcp-gateway)).
  * **2026 Status:** Active; `docker mcp` CLI plugin and `code-mode` / dynamic session tools (`mcp-find`, `mcp-add`) were added ([Docker](https://www.docker.com)).
  * **Features:** Cedar policy engine + default-deny (**Present**); in-session elicitation approval via `@requireApproval` (**Partial/In-client**, not an external Slack/Postgres state machine); Docker container limits and custom interceptor hooks (**Partial**, no built-in loop breaker); standard container/audit log API (**No hash-chaining**).

* **Microsoft MCP Gateway** — [github.com/microsoft/mcp-gateway](https://github.com/microsoft/mcp-gateway)
  * **Language / License / Stars:** C# (~73.4%), MIT, ~1k stars ([Microsoft](https://github.com/microsoft/mcp-gateway)).
  * **2026 Status:** Active; Kubernetes StatefulSet control plane and MCP `2026-07-28` stateless compatibility ([Microsoft](https://github.com/microsoft/mcp-gateway)).
  * **Features:** Microsoft Entra ID + app-role RBAC (**Present**); **no HITL approval**; Redis session/resource sharing exists but **no budget/loop breaker**; **no hash-chained audit**.

* **IBM ContextForge** — [github.com/IBM/mcp-context-forge](https://github.com/IBM/mcp-context-forge)
  * **Language / License / Stars:** Python, Apache 2.0, ~3.4k–5.0k+ stars ([IBM ContextForge](https://github.com/IBM/mcp-context-forge)).
  * **2026 Status:** Very active; v1.1.0 (October 2026), v1.1.2 security patches (December 2026) and `2026-07-28` header support ([IBM ContextForge](https://github.com/IBM/mcp-context-forge)).
  * **Features:** RBAC, guardrail plugins (**Present**); `PendingUserApproval` / admin review flows (**Partial**); rate-limiting middleware and cycle/timeout protections (**Present**); SHA-256 payload hashes for audit correlation (**Partial**, not an append-only hash-chain verify endpoint).

* **Kong AI Gateway (AI MCP Proxy)** — [docs.konghq.com](https://docs.konghq.com)
  * **Language / License:** Lua (OpenResty/NGINX) + Go plugin SDK; `ai-mcp-proxy` is **Enterprise** licensed ([Kong](https://konghq.com)).
  * **2026 Status:** Active; OpenAPI-to-MCP and passthrough listener with Gateway 3.12+ / AI Gateway 2.0.
  * **Features:** AI Policies, ACL, OAuth2 (**Present**); due to the stateless architecture **no built-in async HITL pause**; rate-limiting/metrics (**Present**); Prometheus/logs (**No hash-chaining**).

* **Lasso Security MCP Gateway** — [github.com/lasso-security/mcp-gateway](https://github.com/lasso-security/mcp-gateway)
  * **Language / License / Stars:** Python, MIT, ~400+ stars ([Lasso](https://github.com/lasso-security/mcp-gateway)).
  * **2026 Status:** Active; prompt injection, rug-pull and PII (`presidio`) plugins.
  * **Features:** Plugin guardrails and secret masking (**Present**); **no HITL approval state machine**; basic traffic tracking (`xetrack`), **no budget/loop breaker and no hash-chained audit**.

* **Envoy AI Gateway (Agent Router)** — [github.com/theagentrouter/agent-router](https://github.com/theagentrouter/agent-router)
  * **Language / License / Stars:** Go (control plane) + Envoy/C++ (data plane), Apache 2.0, ~2.5k stars ([Agent Router](https://github.com/theagentrouter/agent-router)).
  * **2026 Status:** Took the name `Agent Router` under the Agentic AI Foundation in September 2026 ([Agent Router](https://github.com/theagentrouter/agent-router)).
  * **Features:** `MCPRoute`, auth and tool filtering (**Present**); **no HITL approval machine**; token-based global rate limit and budget (**Present**); **no hash-chained audit**.

* **agentgateway (Linux Foundation / AAIF)** — [github.com/agentgateway/agentgateway](https://github.com/agentgateway/agentgateway) | [agentgateway.dev](https://agentgateway.dev)
  * **Language / License / Stars:** Rust, Apache 2.0, ~6.8k–6.9k stars ([agentgateway](https://github.com/agentgateway/agentgateway)).
  * **2026 Status:** Fastest-growing OSS MCP/A2A proxy; v1.0.0 (March 2026), v1.4.0 (`2026-07-28` spec support, July 2026), v1.8.x (end of 2026) ([agentgateway](https://github.com/agentgateway/agentgateway)).
  * **Features:** JWT/CEL policy, tool-level RBAC (**Present**); **no Postgres/Slack HITL state machine in the OSS core**; token/rate limit & budget (**Present**); cryptographic/detailed audit logs (**Partial**).

* **Solo.io (kgateway & Solo Enterprise for agentgateway)** — [kgateway.dev](https://kgateway.dev) | [solo.io](https://www.solo.io)
  * **Language / License:** Go (`kgateway`, Apache 2.0) + Rust (`agentgateway`); Enterprise distribution is commercial (`2026.7.1`–`2026.12.1`) ([Solo.io](https://www.solo.io)).
  * **Features:** CEL/JWT RBAC, URL-mode elicitation, prompt guards (**Present**); LLM cost visibility (**Present**); **not focused on a standalone HITL Postgres approval queue and a hash-chained verify endpoint**.

* **Cloudflare MCP Server Portals** — [Cloudflare MCP Portals Docs](https://developers.cloudflare.com/cloudflare-one/access-controls/ai-controls/mcp-portals/)
  * **Language / License:** Proprietary SaaS (Cloudflare One / Zero Trust + Workers).
  * **2026 Status:** Active; Zero Trust Access, DLP, tool aliasing and **Code Mode**, which reduces token bloat ([Cloudflare](https://developers.cloudflare.com/cloudflare-one/access-controls/ai-controls/mcp-portals/)).
  * **Features:** Access/DLP policy (**Present**); **no HITL approval queue**; edge rate limit (**Present**); Logpush SIEM (**No hash-chained audit**). Not self-hosted OSS.

* **Portkey AI Gateway** — [github.com/Portkey-AI/gateway](https://github.com/Portkey-AI/gateway)
  * **Language / License / Stars:** TypeScript, MIT (open-core), ~13k+ stars ([Portkey](https://github.com/Portkey-AI/gateway)).
  * **2026 Status:** Active; OAuth 2.1 credential injection and team-based MCP tool permissions ([Portkey](https://portkey.ai)).
  * **Features:** User/team tool access control (**Present**); **no HITL approval state machine**; LLM budget/rate limit (**Present**); standard log (**No hash-chained audit**).

* **MintMCP (new name: Mintive)** — [mintive.com](https://mintive.com)
  * **Language / License:** Proprietary commercial platform (some MCP servers are open under [github.com/mintmcp/servers](https://github.com/mintmcp/servers)).
  * **2026 Status:** Rebranded as Mintive at the end of 2026 ([Mintive](https://mintive.com)).
  * **Features:** *Mint Guard* JS sandbox/declarative policy (**Present**); **HITL approval (Present)** on high-risk tools; spend/limits (**Present**); **hash-chained / cryptographically signed tamper-evident audit receipts (Present)**. The closest commercial competitor to your idea.

* **Obot** — [github.com/obot-platform/obot](https://github.com/obot-platform/obot)
  * **Language / License / Stars:** Go (+ Svelte/TS UI), MIT, ~1.1k+ stars ([Obot](https://github.com/obot-platform/obot)).
  * **2026 Status:** Active; Virtual MCP (vMCP) and Obot Sentry.
  * **Features:** RBAC/vMCP policy (**Present**); **no HITL approval machine**; central audit log (**No hash-chaining**); **no loop breaker**.

* **Pomerium** — [github.com/pomerium/pomerium](https://github.com/pomerium/pomerium)
  * **Language / License / Stars:** Go, Apache 2.0 (packages are modified Apache 2.0), ~5.1k+ stars ([Pomerium](https://github.com/pomerium/pomerium)).
  * **Features:** Zero-trust, OAuth 2.1 bridge, context-aware access policy (**Present**); **no HITL tool approval, loop breaker or hash-chained audit**.

* **TrueFoundry MCP Gateway** — [truefoundry.com/mcp-gateway](https://www.truefoundry.com/mcp-gateway) | [docs.truefoundry.com](https://docs.truefoundry.com/docs/ai-gateway/mcp/mcp-gateway)
  * **Language / License:** Proprietary commercial enterprise platform.
  * **Features:** RBAC/Virtual MCP (**Present**); **MCP Tool Approval (Present)** — `destructiveHint` and argument-based rules, *Once*/time-limited approval, `_meta.approval_status`; **audit log** (hash-chain not documented); guardrails (**Present**).

* **Invariant Labs / Snyk (`snyk/agent-scan`)** — [github.com/snyk/agent-scan](https://github.com/snyk/agent-scan)
  * **Language / License / Stars:** Python, Apache 2.0, ~3.3k–3.4k stars ([Snyk Agent Scan](https://github.com/snyk/agent-scan)).
  * **2026 Status:** Acquired by Snyk; tool poisoning, rug-pull (hash pinning) and toxic flow scanner. A security scanner, not a gateway proxy.

* **Operant AI MCP Gateway** — [operant.ai/product/mcp-gateway](https://www.operant.ai/product/mcp-gateway)
  * **Language / License:** Proprietary commercial product. Semantic firewall, inline PII redaction, token rate limit, trust zones; not self-hosted OSS.

* **Peta (`dunialabs/peta-core` & Peta Desk)** — [github.com/dunialabs/peta-core](https://github.com/dunialabs/peta-core) | [peta.io](https://peta.io)
  * **Language / License / Stars:** TypeScript (+ Node.js/Postgres), **Elastic License 2.0 (ELv2 — source-available, not OSI-OSS)**, ~60 stars ([Peta](https://github.com/dunialabs/peta-core)).
  * **Features:** RBAC/ABAC policy (**Present**); Slack/Teams/desktop one-click **HITL approval (Present)** with **Peta Desk**; PBKDF2+AES-GCM vault; tamper-evident/scrubbed audit log (**Present**).

* **HumanLayer** — [github.com/humanlayer/humanlayer](https://github.com/humanlayer/humanlayer)
  * **Language / License / Stars:** TypeScript / Go / Python, Apache 2.0, ~13k+ stars ([HumanLayer](https://github.com/humanlayer/humanlayer)).
  * **2026 Status:** Evolved from a HITL approval SDK/library into a multiplayer coding-agent workspace/control plane ([HumanLayer](https://humanlayer.dev)). Not a general-purpose MCP proxy.

* **Java / Spring Boot MCP Gateway Repos (Special Check):**
  * [ashishgituser/springboot-mcp-gateway](https://github.com/ashishgituser/springboot-mcp-gateway): Spring Boot 3.x/4.x, MIT, **1 star** — RBAC tool discovery, quota, audit/metrics. Early stage; no HITL state machine or hash-chain audit.
  * [oalles/springai-mcp-gateway](https://github.com/oalles/springai-mcp-gateway): Spring AI, no license, **15 stars** — OAuth 2.1 + Streamable HTTP integrating reference/tutorial project. No policy/HITL/loop-breaker/audit.
  * [hudy93/mcp-gateway](https://github.com/hudy93/mcp-gateway): MIT, **~6 stars** — Spring Boot routing and circuit-breaker.
  * `w3z4y4/mcp-gateway`: Spring Boot 3.x API gateway/routing project.
  * `AgentPermit4J` (`mat973252/agent-permit4j`, Maven Central `io.github.agentpermit4j`): 1–3 stars, license file unclear; not a proxy/gateway, an in-JVM library.
  * **Higress** ([higress.ai](https://higress.ai)): CNCF Envoy/Istio-based API-to-MCP gateway (recommended for Java backends but itself Envoy/Go-based).

---

### 2. Is the Claim "It Exists in Python/TS/Go, Java Only Has Simple Proxies" True?

**Yes, a verified fact.**
* The industry-standard high-traffic/high-star OSS MCP gateways are in the Python ([IBM/mcp-context-forge](https://github.com/IBM/mcp-context-forge), [lasso-security/mcp-gateway](https://github.com/lasso-security/mcp-gateway)), TypeScript ([Portkey-AI/gateway](https://github.com/Portkey-AI/gateway), [dunialabs/peta-core](https://github.com/dunialabs/peta-core)), Go ([docker/mcp-gateway](https://github.com/docker/mcp-gateway), [theagentrouter/agent-router](https://github.com/theagentrouter/agent-router), [obot-platform/obot](https://github.com/obot-platform/obot), [pomerium/pomerium](https://github.com/pomerium/pomerium)), Rust ([agentgateway](https://github.com/agentgateway/agentgateway)) and C# ([microsoft/mcp-gateway](https://github.com/microsoft/mcp-gateway)) ecosystems.
* All standalone OSS MCP gateway repos on the Java side are reference or early-stage examples that stay in the 1–15 star band ([springai-mcp-gateway](https://github.com/oalles/springai-mcp-gateway), [springboot-mcp-gateway](https://github.com/ashishgituser/springboot-mcp-gateway), [hudy93/mcp-gateway](https://github.com/hudy93/mcp-gateway)).
* The Spring ecosystem offers only building blocks with [Spring AI](https://github.com/spring-projects/spring-ai) and Spring Cloud Gateway; there is no ready-made, self-hosted, governance-focused Java MCP gateway product.

---

### 3. MCP Spec Status (End of 2026)

* **Current Version:** **`2026-07-28`** ([modelcontextprotocol.io/specification](https://modelcontextprotocol.io/specification)). The previous widespread version was `2025-11-25`.
* **Critical Change (`2026-07-28`):** The protocol core was made **stateless**; the traditional `initialize` handshake and `Mcp-Session-Id` were removed, replaced by per-request header/capability and `server/discover` ([MCP Spec](https://modelcontextprotocol.io/specification)).
* **Features Relevant to the Gateway:**
  * **Streamable HTTP:** Replaced legacy HTTP+SSE in `2025-03-26`; in `2026-07-28` the stateless POST/GET flow is standard ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Authorization:** OAuth 2.1 + PKCE (`S256`) and RFC 8707 **Resource Indicators** (confused-deputy prevention via token audience binding) are mandatory/mature; the separation of MCP auth from 3rd-party API auth is clear ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Elicitation (Form & URL Mode):** **URL Mode** (`mode: "url"`), introduced in `2025-11-25`, moves sensitive approval/OAuth/payment flows outside the LLM context (to the browser). In `2026-07-28` this flow moved to the stateless **Multi Round-Trip Requests (MRTR)** model (`input_required` response + the client repeating the request) ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Tasks (Async):** Experimental in `2025-11-25`; in `2026-07-28` it was taken out of the core and became an **official extension** (`tasks/get`, `tasks/update`, `tasks/cancel`) and gained a strict principal-binding requirement.
  * **Sampling:** Although tool-calling was added in `2025-11-25`, it was **officially deprecated in `2026-07-28` (SEP-2577)** ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Tool Annotations:** `destructiveHint`, `readOnlyHint`, `idempotentHint`, `openWorldHint` (available since `2025-03-26`). The gateway can use them as hints in risk classification but must not rely on them alone against a malicious/incomplete server, and should override them with YAML policy.
* **How Should the Connection Be Held While Waiting for Human Approval?**
  * For human approval that will take minutes/hours, keeping the HTTP connection open and waiting on a Java virtual thread is **wrong** (it conflicts with proxy/LB timeouts and the `2026-07-28` stateless structure).
  * **Correct Architecture (Hybrid):**
    1. **Primary (`2026-07-28` compatible):** The gateway intercepts the `tools/call` request, records it in Postgres as `PENDING`, and returns to the client either a **Tasks extension** task handle (polling) or **MRTR / URL-Mode elicitation** (`input_required` + web/Slack approval link). When the human approves, the agent completes the call with the approval token / idempotency key.
    2. **Secondary (Short timeout / legacy client):** If the client does not support async Tasks and the approval SLA is kept short (e.g. <30–60 s), wait on a virtual thread only within this short window, and close the connection with fail-closed (`EXPIRED`) when time runs out.

---

### 4. Java Stack Status (End of 2026)

* **Java 25 LTS:** Released as **GA on September 16, 2025**, the active production LTS release (Oracle Premier support until September 2030) ([OpenJDK](https://openjdk.org)).
* **Spring Boot 4.x:** **4.0** was released at the end of November 2025 (Spring Framework 7, Jakarta EE 11, modular auto-configuration, JSpecify null-safety); then **4.1** (June 2026) and **4.2** (November 2026, SSRF `InetAddressFilter` and OTLP/Observability improvements) were released ([Spring Boot Blog](https://spring.io/blog)). **Note:** 4.0 OSS support ends at the end of December 2026; use **Spring Boot 4.2** directly.
* **Spring AI & MCP Support:** **Spring AI 2.0 GA** (June 2026) and **Spring AI 2.1.0 GA** (November 2026, on Spring Boot 4.2) were released ([Spring AI Blog](https://spring.io/blog)).
  * The `mcp-spring-webmvc` and `mcp-spring-webflux` artifacts moved from the `io.modelcontextprotocol.sdk` group to the `org.springframework.ai` group (`spring-ai-starter-mcp-server-webmvc`, `spring-ai-starter-mcp-server-webflux`, `spring-ai-starter-mcp-client-webflux`) ([Spring AI](https://github.com/spring-projects/spring-ai)).
  * The underlying MCP Java SDK (`io.modelcontextprotocol.sdk:mcp` / `mcp-bom`) moved to the `1.0.x`/`2.x` line; Spring AI 2.1.0 supports the **`2026-07-28` stateless MCP** spec ([Spring AI](https://spring.io/blog)).
* **Is There a Ready-Made MCP Gateway / Tool Approval?**
  * **Tool Approval EXISTS (in-agent):** Spring AI 2.1.0 brought stateless **Tool Call Confirmations** with `ToolCallingManager`, `ToolCallConfirmationRequiredException`, `ToolCallDecision` and `ToolCallConfirmationPolicy` ([Spring AI](https://spring.io/blog)). However this works *inside* the Spring AI agent application; it is not a standalone MCP proxy placed in front of Claude Desktop/Cursor or Python/TS agents.
  * **NO Ready-Made MCP Gateway:** Spring AI does not offer a multi-server MCP gateway product on its own.

---

### 5. Name Collision ("AgentGate4J" / "AgentGate")

* **`AgentGate` Is Directly Taken:**
  * [github.com/monteslu/agentgate](https://github.com/monteslu/agentgate) / [agentgate.org](https://agentgate.org) (~48 stars, ISC, TypeScript): An open-source project that offers exactly a read-through proxy for AI agents + **HITL write approval** + **MCP server**.
  * [agentgatelabs.com](https://agentgatelabs.com): Commercial product/landing page is active.
  * Also [agentgateway](https://github.com/agentgateway/agentgateway) (Linux Foundation, ~6.9k stars) is very close as a name.
* **`AgentGate4J`:** There is no established project/artifact under this name on GitHub and Maven Central; similar names exist on the JVM (`AgentPermit4J` / `io.github.agentpermit4j` on Maven Central, `AgentFlow4J`, `FastMCP4J`).
* **Risk:** **High brand/search collision.** When "AgentGate4J" is mentioned, developers will assume it is a Java port of `monteslu/agentgate` or the Linux Foundation's `agentgateway`. Choosing a unique name for the CV/OSS (e.g. *QuorumGate*, *MCPGuard4J*, *VetoMCP*, *LedgerGate*) would be much healthier.

---

### 6. Verdict

* **(a) As a Portfolio / CV Project:** **Makes a lot of sense.** The combination of Java 25 + Spring Boot 4.2 + Spring AI 2.1 + Postgres HITL state machine + Redis loop/rate breaker + SHA-256 hash-chain audit + Angular is a strong showcase of "real system design and security engineering", especially for enterprise Java, fintech and ERP roles.
* **(b) As an OSS Product:** **No as a general MCP gateway, yes in a narrow niche.** The general traffic/OAuth/routing market is dominated by `agentgateway` (Rust, 6.9k stars), `IBM/mcp-context-forge` (Python, 3.4k–5k+ stars), `docker/mcp-gateway` (Go) and on the commercial side `Mintive` / `TrueFoundry` / `Cloudflare`. However, there is no **OSI-compliant (Apache 2.0/MIT), self-hosted, embedded in the Java/JVM enterprise ecosystem, cryptographically auditable + HITL-focused** MCP governance proxy (the closest HITL-focused competitor `Peta` is ELv2 licensed and TypeScript; `Mintive`/`TrueFoundry` are closed/commercial).

* **Main Differentiator:**
  The combination of three features under one roof with **real production discipline**:
  1. **Runtime Schema Pinning (Rug-Pull Protection):** If the hash of an upstream MCP server tool schema/description changes, automatically block the call or drop it to `HIGH` risk approval (enforce at the gateway what `snyk/agent-scan` does statically).
  2. **Separation-of-Duties + `2026-07-28` Async HITL State Machine:** The requesting user cannot approve their own request; persistent `PENDING->APPROVED/REJECTED/EXPIRED` transitions in Postgres + fail-closed timeout + MCP Tasks / URL-mode elicitation.
  3. **Tamper-Evident Audit + Independent Verify Endpoint/CLI:** A SHA-256 chain of each tool call + policy version + approval signature and an `/audit/verify` endpoint.

* **What to Cut and Add in the MVP:**
  * **Cut:**
    * **MCP Sampling proxy:** Deprecated in the `2026-07-28` spec.
    * **LLM routing / token cost:** Do not enter Portkey/agentgateway territory; stay only in the `tools/call` + `tools/list` governance layer.
    * **Multi-channel notification & heavy Angular CRUD:** In the MVP, instead of Slack/Teams/Email, build only an **Angular Approval Inbox + Webhook (a single Slack adapter)** + an Audit Chain Verifier screen; leave the YAML policy editor as a CLI/GitOps file in the MVP.
  * **Add / Update:**
    * **Spring Boot 4.2 + Spring AI 2.1.0** (instead of 4.0, because of the support period).
    * **MCP `2026-07-28` Stateless + Tasks Extension / URL-mode elicitation** support (to avoid locking threads on long-waiting approvals).
    * **PII/Secret masking + SSRF/URL allowlist** in the parameter-based risk rule engine (with Spring Boot 4.2 `InetAddressFilter`).
    * **A distinctive name change** (a collision-free brand instead of `AgentGate4J`).
