# Phase 3a — Result: human approval state machine

Date: 17 December 2026. Status: **done** (the approval screen is in 3b).
Gemini 4 Neon wrote the code; the task briefs, build, tests, review and docs were done by Claude.
Gemini's first output had a single test failure (property precedence in the restart test),
fixed through feedback.

## "Done" criteria

| Criterion | Evidence |
|---|---|
| A pending approval survives a gateway restart and can still be approved | `ApprovalRestartTest`: PENDING in context A, A shuts down, approval + execution in B, the balance increases once |
| A user approving their own request is rejected | `ApprovalFlowTest.separationOfDuties…`: `ayse` and the agent itself get 403, `mehmet` gets 200 |
| An expired call never reaches the upstream | `…expiredApprovalCannotBeApprovedOrExecuted`: approval 409, `check_approval` rejection, the account was never opened |
| The same approval is not applied twice | `…concurrentAndRepeatedCheckApprovalExecutesUpstreamOnlyOnce`: 5 concurrent + 1 repeat, a single refund ID, balance changes once |

`./mvnw clean verify`: 145 tests, 0 failures (Docker 29.10.2, Testcontainers 2.0.5, Postgres 17).
Verified by hand with the `dev` profile: the gateway started Postgres with `compose.yaml` and Flyway created the schema.

## What was built

- **State machine (Postgres, Flyway `V1__approvals.sql`).** `PENDING → APPROVED | REJECTED |
  EXPIRED`. Each transition is a single conditional `UPDATE` (state + `version` + expiry); 0 rows
  means the transition is rejected. So of two concurrent approvers, only one wins.
- **Gateway flow (ADR-002).** HIGH risk → PENDING record → wait at most `sync-wait` (30 s, upper
  limit 60) → if there is no decision, the agent gets `approval_id`, status and the approval link
  (also as `structuredContent`). The agent polls with `gateway.check_approval`.
- **Single execution.** The call that wins the conditional transition `APPROVED + NOT_STARTED →
  RUNNING` goes to the upstream; the result is stored and later queries get the stored result.
  Execution uses the arguments in the record; the agent cannot change the arguments after approval.
- **Separation of duties.** The approver (`sub`) cannot be the requesting agent or the user on
  whose behalf it acts. The approval API requires the `vetogate:approve` scope.
- **Expiry.** A scheduled job turns PENDING records past their time into EXPIRED; in addition,
  every approval and execution checks the time itself (fail-closed even if the job is late).
- **Privacy.** Another agent's approval returns "not found". The webhook does not send arguments;
  if `webhook-secret` is set, it carries an HMAC-SHA256 signature (`X-Vetogate-Signature`).
- **No Tasks extension.** MCP Java SDK 2.2 has no support for it, so only the `check_approval`
  path was implemented (the fallback of ADR-002 item 4).

## Known gaps

- **No approval screen** (Phase 3b, Angular). For now approvals are given through the REST API.
- **A record left in `RUNNING`** (if the process crashes during execution) is not re-executed
  automatically; this is deliberate to prevent the risk of double payment. Admin intervention is needed.
- **A single duration for approval and execution** (`ttl`, 15 min). The execution window of a
  call approved late may be short.
- **Arguments are plain JSON in the database.** Sensitive field masking is in Phase 7 (PII masking).
- **Pin records are still in memory**; moving them to Postgres is the next step.
- **Docker Desktop** was installed on this machine (17 December 2026); it must be running for the tests.
