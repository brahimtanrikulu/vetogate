# Phase 4 — Result: budget, rate limit and loop breaker

Date: 18 December 2026. Status: **done**.
Gemini 4 Neon wrote the code; the task briefs, build, tests, review, ADR and docs were done by Claude.
The first output had two test failures. One was a raw-HTTP MCP call getting 400; the other was the
test Postgres hitting its connection limit. Both were fixed through feedback.
Decisions: [ADR-005](../adr/ADR-005-budget-and-loop-breaker.md).

## "Done" criteria

| Criterion | Evidence |
|---|---|
| A load test cuts off at the limit | `BudgetLoadTest`: agent limit 20, 50 concurrent calls. Exactly 20 calls reach the upstream, 30 get `budget_exceeded` |
| The loop scenario is stopped at the Nth call | `LoopBreakerTest`: threshold 5, the 5th call gets `loop_detected`. While the circuit is open, the same tool is also rejected with different parameters; once the circuit is reset, the call passes again |
| Calls are rejected while Redis is down | `RedisDownTest`: in `deny` mode `budget_unavailable` is returned and the upstream is never reached. In `allow` mode the call passes. The circuit API returns 503 |

`./mvnw clean verify`: 182 Java tests + 39 UI tests, 0 failures (Redis 8 and Postgres 17 via Testcontainers).

Demo run by hand (`dev` profile, Postgres + Redis via compose):

```
6) Loop scenario
   [1..4] db.read_customer {customerId=C-2} -> C-2: Demo Customer Two, segment: corporate
   [5] db.read_customer {customerId=C-2} -> Loop detected; the circuit for tool 'db.read_customer' is open. Try again in 60 seconds.
7) Manual reset
   DELETE /api/circuits/5185…c329 -> HTTP 204
   Call passed after reset: C-2: Demo Customer Two, segment: corporate
```

## What was built

- **Budget counters (Redis, single Lua script).**
  - Per session, agent and user, in a fixed window (default 1 hour), three metrics are counted:
    call count, total upstream time and the tokens declared by the agent
    (`_meta["vetogate/tokens"]`).
  - All limits are checked first, then the counters are incremented. A rejected call does not consume budget.
- **Loop breaker.**
  - If the same agent + user + tool + canonical parameter digest is seen N times within the window,
    the circuit opens. During the cooldown, the circuit rejects every call to that tool.
  - The session is not part of the loop key; it cannot be bypassed by changing sessions.
- **Circuit management.** `GET /api/circuits` and `DELETE /api/circuits/{id}` (scope `vetogate:admin`).
  With developer login, a token carrying this scope can be obtained with `"admin": true`.
- **Fail-closed.**
  - If Redis cannot be reached within 500 ms, the call is rejected.
  - With `vetogate.budget.on-redis-failure=allow` the call passes; in that case a warning is logged.
- **Order.**
  - First policy, then the budget and loop check, then human approval.
  - A call rejected by policy does not consume budget.
  - `gateway.check_approval` is exempt from the budget and the loop breaker.
- **Shared canonical digest.** Schema pinning and the loop breaker use the same canonical JSON +
  SHA-256 helper (`common/CanonicalHash`).

## Known gaps

- **Fixed window.** At a window boundary, up to twice the limit can pass in a short time. A sliding window is a later improvement.
- **The token declaration cannot be verified.** It limits the cost of an honest agent; it is not protection against an attacker.
- **Redis Cluster is not supported.** The script assumes a single node or Sentinel; Cluster needs a hash tag.
- **No different limits per agent or user.** Everyone gets the same limits; per-identity limits could move into the policy file.
- **No circuit screen.** Circuits are managed only through the REST API; they could be added to the approval screen as a tab.
- **Rejection decisions are not yet written to a durable record.** The audit chain is in Phase 5.
