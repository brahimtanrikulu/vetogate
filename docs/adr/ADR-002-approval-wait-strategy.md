# ADR-002: Connection strategy while waiting for human approval

Status: Accepted, 17 December 2026. The Tasks extension item will be verified in Phase 3.

## Context

Approving a HIGH-risk call can take minutes or hours. Holding the HTTP connection open for that
long causes problems:
- load balancer and proxy timeouts,
- conflict with the 2026-07-28 stateless model,
- loss on restart.

Elicitation in MRTR asks for input from the **client that started the request**. Separation of
duties requires the approval to come from **a different person**. Elicitation therefore cannot be
used as the approval channel.

## Decision

1. The approval record is always written to Postgres first as `PENDING`. This is the source of truth.
2. **Short synchronous wait:** the gateway waits at most `approval.sync-wait`
   (default 30 s, upper limit 60 s). If a decision arrives in that time, the result is returned
   directly.
3. **If no decision arrives in time**, the tool result is returned with `isError=true` and
   carries:
   - `approval_id`,
   - status `PENDING`,
   - a link to the approval screen.

   The gateway catalog also gets a `gateway.check_approval(approval_id)` tool. The agent polls
   the status with it. When the approval is APPROVED, the gateway forwards the original call to
   the upstream **once** (idempotency key) and returns the result from this tool.
4. **Tasks extension:** if the client declares support for `io.modelcontextprotocol/tasks`, the
   PENDING call is returned as a task handle. Support in Spring AI 2.1 / SDK 2.2 will be verified
   in Phase 3. If there is no support, item 3 is the only path.
5. **Fail-closed:** an `EXPIRED` or `REJECTED` call never reaches the upstream. When the time
   runs out, `check_approval` returns a rejection.

## Consequences

- Works with any MCP client; no special client support is needed.
- The agent must call `check_approval`. The demo agent does this. For real LLM agents, the tool
  description will be written to guide them.
