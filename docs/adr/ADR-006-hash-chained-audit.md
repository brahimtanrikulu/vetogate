# ADR-006: Hash-chained audit log

Status: Accepted, 18 December 2026.

## Context

Phase 5 must answer "which agent did what, on whose behalf, under which policy version and who
approved it" in a way that tampering can be detected afterwards. Audit records live in Postgres
(ADR-004).

## Decisions

**1. One append-only table, one global chain.**
- Every record carries `seq` (gapless, starting at 1), `prev_hash` (the previous record's hash;
  64 zeros for the first) and `hash`.
- A single chain (not one chain per agent) keeps verification simple. It also makes deleting or
  reordering records detectable across all agents.

**2. Single writer through a Postgres advisory lock.**
- Each append runs in one transaction:
  1. take `pg_advisory_xact_lock(<constant>)`,
  2. read the head,
  3. insert `seq + 1`.
- Concurrent gateway instances therefore never fork the chain.
- Cost: appends are serialized. This is acceptable for a security gateway whose call rate is
  bounded by Phase 4 budgets. Batching appends is a later optimization.

**3. Length-prefixed hash input instead of canonical JSON.**
- The hash covers this UTF-8 text: `VGA1\n` followed by `<name>=<byte length>:<value>\n` for 18
  fields in a fixed order. `null` is written as `-1:`.
- An independent verifier can re-implement this in a few lines, with no JSON escaping rules and no
  ambiguity.
- `details` is stored as canonical JSON **text** (not `jsonb`), so Postgres never re-formats it.
  It is hashed as an opaque string.
- `occurred_at` is truncated to microseconds and written with exactly 6 fraction digits, because
  that is the precision Postgres keeps.

**4. No raw arguments in the audit log.**
- The log stores `args_hash` (canonical SHA-256 of the arguments), never the argument values.
- Raw values of approved HIGH-risk calls already live in the `approvals` table, which can be purged
  or masked on its own schedule. The audit chain never has to be rewritten for privacy reasons.

**5. Fail-closed on decision records.**
- These records must be written before the call proceeds: `tool_call.forwarded`,
  `approval.requested` and `budget.redis_failure_allowed`.
- If the write fails, the call is rejected (`audit_unavailable`). `vetogate.audit.on-failure=allow`
  turns this off.
- Outcome records (`tool_call.completed`, `approval.executed`, `approval.expired`, decisions on
  approvals) are written after the fact. If such a write fails, an ERROR is logged and the call
  is not affected.
- Every call that reached an upstream has a preceding record. Some outcomes may be missing.

**6. Two kinds of protection, honestly stated.**
- *Inside the database:*
  - a trigger rejects `UPDATE` and `DELETE`;
  - the chain detects edits, deletions and reordering made by anyone who bypasses the trigger.
- *Against a database administrator who rewrites the whole chain consistently:*
  - the chain alone cannot detect this;
  - periodic **checkpoints** (head `seq` + `hash`, optionally HMAC-signed) are appended to a file
    outside the database;
  - the CLI verifies that the chain still contains every exported checkpoint.
  - Shipping checkpoints off-host (object storage, a ticket, an email) is the operator's job.

**7. Independent CLI verifier.**
- `vetogate-audit-cli` re-implements the hash format without depending on gateway code.
- It verifies straight from Postgres (JDBC, password taken from an environment variable) or from
  an NDJSON export.
- A shared bug would make both verifiers wrong in the same way, so the gateway test suite
  cross-checks: the gateway writes a chain and the CLI verifies it.

## Consequences

- Throughput of audited calls is bounded by the serialized append (one short transaction per record).
- Verification is O(n) over the whole chain and runs in batches with constant memory. Verifying
  from the last trusted checkpoint is a possible future optimization.
- Changing the hash format requires a new prefix (`VGA2`) and a verifier that understands both.
