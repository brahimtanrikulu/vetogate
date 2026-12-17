# 🛡️ Vetogate

**The security gate between AI agents and company systems.**

Vetogate is a gateway that sits in the middle of every tool call an AI agent makes over
[MCP](https://modelcontextprotocol.io) and checks it. It is written in Java and Spring Boot.
It does not let a risky operation through without human approval, it protects the budget,
and it records everything in a tamper-evident way.

```mermaid
flowchart LR
    A["🤖 AI agent<br/>Claude, Cursor,<br/>your own agent"]
    V{{"🛡️ VETOGATE<br/>security gate"}}
    P["💳 Payment service"]
    D["🗄️ Database"]
    E["🏭 ERP / internal API"]
    H["👤 Approver<br/>human"]

    A -- "tool call" --> V
    V -- "if allowed" --> P
    V -- "if allowed" --> D
    V -- "if allowed" --> E
    V -. "asks if risky" .-> H

    classDef agent fill:#E8F1FF,stroke:#0A84FF,stroke-width:2px,color:#0B2545
    classDef gate fill:#FFF4E5,stroke:#FF9F0A,stroke-width:3px,color:#3D2200
    classDef sys fill:#EAF8EE,stroke:#30D158,stroke-width:2px,color:#0B3D1B
    classDef human fill:#F3EDFF,stroke:#BF5AF2,stroke-width:2px,color:#2E1452
    class A agent
    class V gate
    class P,D,E sys
    class H human
```

> 📊 **Illustrated walkthrough:** [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): the journey
> of a call, the demo scenario, the approval flow and the audit chain, all as diagrams.

## Why?

| Risk | Example | Vetogate's answer |
|---|---|---|
| 🔓 Security | An agent fooled by prompt injection calls `refund_payment` | Policy + **human approval** |
| 💸 Cost | An agent stuck in a loop makes hundreds of calls | Budget + **loop breaker** |
| 🕵️ Audit | "Which agent did this, on whose behalf, who approved it?" | **Hash-chained** audit log |

**Isn't in-agent approval enough?** Frameworks like Spring AI 2.1 can ask for approval inside
the agent's own code. But if the agent is compromised, or another client (Claude Desktop,
Cursor, a Python agent) is used, that protection disappears. Vetogate sits
**outside** the agent, so it cannot be bypassed.

## Features

| | Feature | Status |
|---|---|---|
| 🔀 | Merge multiple MCP servers into one catalog (`payments.get_balance`), HTTP and stdio | ✅ Phase 1 |
| 🪪 | Agent and user identity (JWT), session and correlation IDs; request without a token gets 401 | ✅ Phase 1 |
| 📏 | YAML policies, risk by parameter (`amount > 1000 → HIGH`), SSRF allowlist | ✅ Phase 2 |
| 🧬 | Schema pinning: block if a tool's definition changes silently | ✅ Phase 2 |
| 👤 | Human approval: separation of duties, reject on timeout (fail-closed), survives restarts | ✅ Phase 3 (API + screen) |
| ⚡ | Budget and rate limit (session/agent/user), loop breaker, reject when Redis is down | ✅ Phase 4 |
| 📜 | Hash-chained audit log, `verify` API, independent CLI verifier, checkpoints, audit screen | ✅ Phase 5 |
| 🎬 | One-command demo with `docker compose up` | Phase 6 |

Detailed plan: [docs/ROADMAP.md](docs/ROADMAP.md)

## Tech stack

Java 25 · Spring Boot 4.2 · Spring AI 2.1 · MCP Java SDK 2.2 · MCP spec **2026-07-28**
· PostgreSQL · Redis · Angular · JUnit 5 · Testcontainers

## Quick start

Requirements: **JDK 25** and **Docker** (for Postgres in tests and locally). Maven is not
needed; the project's wrapper is used.

```bash
# Tests: agent → Vetogate → two fake servers (HTTP + stdio), including identity tests
./mvnw test            # Windows: .\mvnw.cmd test
```

> If the `java` on your PATH is another version, set `JAVA_HOME` to JDK 25; the wrapper uses it.

Manual run (`install` once, then three terminals):

```bash
# 0) Install the modules and build fake-db's executable jar (once)
./mvnw install -DskipTests

# 1) Fake payments MCP server (port 8081)
./mvnw -pl vetogate-fake-payments spring-boot:run

# 2) Vetogate with the local dev profile (port 8080, endpoint /mcp).
#    Postgres runs in Docker (compose.yaml); the fake database is started as a subprocess.
./mvnw -pl vetogate-gateway spring-boot:run -Dspring-boot.run.profiles=dev

# 3) Sample agent: shows the 401, lists the catalog, calls tools, then requests a refund
#    that needs approval and waits until it is decided (5 min at most), finally trips
#    the loop breaker and resets the circuit via the admin API
./mvnw -pl vetogate-demo-agent spring-boot:run

# 4) Open the link the agent printed in a browser: http://localhost:8080/approvals/<id>
#    Type mehmet under "Developer login" and approve. ayse cannot approve her own request.
```

Expected output:

```
1) Request without a token
   HTTP 401 (expected: 401)
2) Identity: agent=demo-agent, on behalf of=ayse
3) Unified catalog
   - payments.get_balance: Returns the balance of an account.
   - payments.refund_payment: Refunds a payment and returns the refund ID.
   - db.read_customer: Reads a customer record.
   - gateway.check_approval: Queries the status of a tool call awaiting human approval. …
4) Calls
   db.read_customer {customerId=C-1} -> C-1: Demo Customer One, segment: retail
   payments.get_balance {accountId=ACC-1} -> ACC-1 balance: 1500.00
5) Human approval scenario
   Trying a refund that needs approval (≈30 s wait)…
   Waiting for approval: http://localhost:8080/approvals/33e368f7-…
   Approved, result: Refund done: ACC-1 1500.0 (refund 2ab70c91-…)
6) Loop scenario
   [1..4] db.read_customer {customerId=C-2} -> C-2: Demo Customer Two, segment: corporate
   [5] db.read_customer {customerId=C-2} -> Loop detected; … circuit opened.
7) Manual reset
   DELETE /api/circuits/5185…c329 -> HTTP 204
   Call after reset passed: C-2: Demo Customer Two, segment: corporate
```

The `dev` profile uses publicly known fixed keys and is for local development only.
In production the gateway will not start without the following:

| Setting | Purpose |
|---|---|
| `VETOGATE_REQUEST_STATE_SECRET` | Signs the state of multi-round MCP requests (at least 32 bytes) |
| `spring.security.oauth2.resourceserver.jwt.issuer-uri` (or `jwk-set-uri`) and `audiences` | Validates agent tokens with your identity provider |
| `VETOGATE_POLICY_LOCATION` | Policy file, e.g. `file:/etc/vetogate/policy.yml` |
| `VETOGATE_DB_URL`, `VETOGATE_DB_USER`, `VETOGATE_DB_PASSWORD` | PostgreSQL for approval records |
| `vetogate.audit.checkpoint.file` (+ `.secret`) | Exports the audit chain head periodically (optionally HMAC-signed) so a rewritten chain is detected |
| `VETOGATE_REDIS_HOST`, `VETOGATE_REDIS_PORT` | Budget counters and loop breaker. If unreachable, calls are rejected (`vetogate.budget.on-redis-failure`) |

Policy example (the first matching rule decides, no match means deny):

```yaml
version: "2026-12-17.1"
rules:
  - id: read-only
    tools: ["payments.get_balance", "db.read_*"]
    effect: allow
    risk: LOW                 # LOW: pass · MEDIUM: log and pass · HIGH: human approval
  - id: big-refund
    tools: ["payments.refund_payment"]
    when: [{arg: amount, op: gt, value: 1000}]
    effect: allow
    risk: HIGH
  - id: no-delete
    tools: ["db.delete_*"]
    effect: deny
```

`db.delete_customer` is forbidden in the dev policy, so it does not appear in the demo catalog.

**How does human approval work?** For a HIGH-risk call (e.g. a refund over 1000), `PENDING`
is first written to Postgres; the gateway waits briefly (30 s by default). If no decision
arrives, `approval_id` is returned to the agent, which polls with `gateway.check_approval`.
The approver decides on the **approval screen** (`/approvals/`) or via the REST API:

<p>
<img src="docs/phase-3/img/approval-list.png" alt="Approval list" width="520">
<img src="docs/phase-3/img/separation-of-duties.png" alt="Self-approval rejected" width="190">
</p>

The screen shows parameters as plain text only. It makes invisible and direction-changing
Unicode characters visible and warns about them, because an agent hit by prompt injection
could try to mislead the approver with such characters.

```bash
# Pending (the token must have scope: vetogate:approve)
curl -H "Authorization: Bearer $APPROVER_TOKEN" http://localhost:8080/api/approvals?status=PENDING
# Approve / reject (a reason is required for reject)
curl -X POST -H "Authorization: Bearer $APPROVER_TOKEN" -H "Content-Type: application/json" \
     -d '{"reason":"checked"}' http://localhost:8080/api/approvals/<id>/approve
```

The agent that made the request and the user it acts for cannot approve their own request.
An approved call runs only once, with the arguments on record. An expired call never reaches
the upstream.

Upstream definition (`application.yml`):

```yaml
vetogate:
  upstreams:
    payments:                     # becomes payments.* in the catalog
      url: https://payments.internal/mcp
    db:                           # stdio: the gateway starts it as a subprocess
      command: npx
      args: [-y, some-mcp-server]
```

## Project structure

```
vetogate-gateway/          Gateway (the actual product)
  catalog/                 Single call point, unified catalog, schema pinning
  policy/                  YAML policy loader and decision engine
  approval/                Approval state machine, REST API, webhook (Postgres)
  budget/                  Budget counters, loop breaker, circuit API (Redis)
  audit/                   Hash-chained audit log, verify, checkpoints, audit API
  ui/                      Serves the approval screen, developer login
  security/                JWT validation, agent/user/session identity
  upstream/                HTTP and stdio connections to the backing MCP servers
  web/                     Correlation ID
vetogate-ui/               Approval and audit screens (Angular 22), embedded in the gateway jar
vetogate-audit-cli/        Independent audit chain verifier (no Spring, no gateway code)
vetogate-fake-payments/    Fake payments MCP server (HTTP)
vetogate-fake-db/          Fake customer database MCP server (HTTP or stdio)
vetogate-demo-agent/       Sample agent
docs/
  ARCHITECTURE.md          Illustrated walkthrough
  ROADMAP.md               Phases and "done" criteria
  RESEARCH.md              Market and technical research
  adr/                     Architecture decision records
  phase-0/                 Name check, versions, first spike result
  phase-1/ … phase-5/      Phase results and known gaps
```

## Status

🚧 **Early development.** Phases 0–5 are done: authenticated unified catalog, YAML policy,
schema pinning, durable human approval with a review screen, budgets and loop breaker, and a
hash-chained audit log with an independent verifier. Next: translating the remaining Turkish
code and docs to English, then Phase 6 (one-command demo, tests, docs).
Not yet suitable for production use.
