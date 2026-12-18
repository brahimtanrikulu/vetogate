# ADR-005: Budget counters and loop breaker

Status: Accepted, 18 December 2026.

## Context

Phase 4 limits how many calls an agent can make and stops an agent that gets stuck in a loop.
Counters live in Redis (ADR-004). This ADR fixes the counter algorithm, the key layout, the scope
of the loop breaker and the behavior when Redis is unreachable.

## Decisions

**1. Fixed window, single Lua script.**
- One Lua script runs on every call. In order, it checks: the open circuit, the loop counter and
  the budget counters of the three scopes.
- Everything is checked first, and counters are incremented only if all checks pass. A rejected
  call does not consume budget.
- The script runs atomically as a single command. So out of 50 concurrent calls, exactly the
  limit number get through.
- A sliding window (sorted set) would be fairer. But it costs an O(log n) write per window on
  every call. Up to 2x the limit can get through at a window boundary; this was accepted.

**2. Time comes from Redis.**
- The window number is computed from the Redis clock with the `TIME` command.
- Multiple gateway instances see the same window even if their clocks differ.

**3. Three scopes: session, agent, user.**
- An agent that does not send a session ID gets a new session on every request (ADR-003). The
  session limit can therefore be bypassed on its own; agent and user limits are always applied
  separately.
- The user scope is skipped if `on_behalf_of` is absent.
- Metrics: call count, total upstream time and the tokens declared by the agent.
  - The token declaration is read from `_meta["vetogate/tokens"]`.
  - The declaration cannot be verified. It limits the cost of an honest agent and gives no
    protection against an attacker.

**4. The loop breaker works at the agent + user + tool level, not per session.**
- If the same tool is seen with the same canonical parameters N times within the window, the
  Nth call is rejected.
- The circuit for that agent + user + tool then stays open for the cooldown period. During this
  time, calls with different parameters are also rejected. A looping agent therefore cannot
  continue by changing a parameter slightly.
- The circuit can be reset manually: `DELETE /api/circuits/{id}`, which needs the
  `vetogate:admin` scope.

**5. No raw identifiers in keys.**
- Agent, user and tool names enter the key as a SHA-256 digest.
- A name containing `:` or a control character therefore cannot write to another scope's counter.
- Readable information is kept in the value (JSON) of the circuit record.

**6. If Redis is unreachable: deny by default.**
- `vetogate.budget.on-redis-failure=deny` is the default. With `allow`, the call goes through and
  a warning is logged.
- The command and connection timeout is 500 ms. The decision is made quickly, and the agent does
  not hang while waiting for Redis.
- Duration recording happens after the call. A failure of this recording does not affect the call.

**7. Exemptions.**
- `gateway.check_approval` is not counted, because an agent polls one approval many times.
- `tools/list` is not counted.
- A call rejected by policy never reaches the budget.

## Consequences

- A multi-key script needs all its keys in one Redis Cluster slot. *Update (post-MVP):* every
  script call now uses one hash tag (`{...}`). `vetogate.budget.key-sharding` picks the layout:
  - `tenant` (default): all budget counters of a tenant share one tag. One script checks the
    session, agent and user scopes and consumes them only when none rejects, so a rejected call
    changes no counter. Cost: all budget traffic of one tenant (or of the whole gateway, in
    single-tenant mode) goes to one shard.
  - `scope`: one tag per session, agent and user, so load spreads over more shards. Scopes are
    checked in separate scripts; when a later scope rejects, earlier ones are rolled back, and
    concurrent calls can briefly see that consumption and be rejected too.
  Changing the setting changes the key names, so counters start from zero; old keys expire by TTL.
- Losing counters (Redis restart) resets the budget. It is not the loss of a security record; the
  audit log is kept in Postgres (Phase 5).
