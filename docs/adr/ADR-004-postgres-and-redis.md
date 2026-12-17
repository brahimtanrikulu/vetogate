# ADR-004: Why Postgres and Redis

Status: Accepted, 17 December 2026.

## Decision

**Postgres:** approval records, policy versions, schema pins and the audit chain.

Rationale:
- Approval state transitions need transactions and optimistic locking.
- Loss on restart is not acceptable.
- An advisory lock provides the single ordered writer of the audit chain.
- Queryable history is needed (audit search screen).

**Redis:** rate limit counters, loop windows and session TTLs.

Rationale:
- Every tool call needs an atomic increment and expiry (`INCR` + `EXPIRE`, Lua script).
- Multiple gateway instances share the same counters.
- Losing a counter is not losing a security record.

**If Redis is unreachable:** the default behavior is fail-closed, meaning the call is rejected.
It is configurable with `budget.on-redis-failure=deny|allow`, and the decision is written to the audit log.

## Rejected option

Keeping the counters in Postgres too. It creates write load and row-lock contention on every
call. It would be enough for a single-instance demo, but Redis is needed to explain the
multi-instance scenario.
