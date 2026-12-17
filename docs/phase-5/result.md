# Phase 5 — Result: hash-chained audit log

Date: 18 December 2026. Status: **done**.
Gemini 4 Neon wrote the code. Claude wrote the task briefs, built, tested and reviewed it, and wrote
the ADR and the docs. Review and manual testing found four defects, all fixed through feedback:
- a shade plugin configuration clash in the CLI module;
- a missing space in an SQL statement (a Java text block stripped it);
- a test that failed by chance because `-42` can occur inside a random UUID;
- the SPA forward for `/approvals/audit` was missing, so opening that URL directly returned 401.

Decisions: [ADR-006](../adr/ADR-006-hash-chained-audit.md). From this phase on, all project
artifacts are written in English.

<img src="img/audit-log.png" alt="Audit log screen" width="640">

## "Done" criteria

| Criterion | Evidence |
|---|---|
| A record edited in the database is detected by verify, and the break point is reported | `AuditChainTest` covers three cases with the append-only trigger disabled: an `UPDATE` of `agent_id` gives `hash_mismatch` at that seq; a `DELETE` gives `seq_gap`; rewriting a hash and the next `prev_hash` is also caught |
| The chain stays intact under concurrent load | `AuditConcurrencyTest`: 20 threads × 25 appends produce seq 1..500 with no gap and a valid chain |

`./mvnw clean verify`: 197 gateway tests, 6 CLI tests and 52 UI tests (Vitest), 0 failures.

Manual end-to-end run (`dev` profile, Postgres and Redis via compose):

```
8) Audit chain
   Verify: valid=true, checked=16, lastSeq=16, headHash=a18fc0c4…107f
   16 tool_call.completed db.read_customer ALLOW
   15 tool_call.forwarded db.read_customer ALLOW
   14 circuit.reset - -
   13 tool_call.rejected db.read_customer DENY

$ java -jar vetogate-audit-cli.jar verify --jdbc-url … --password-env VG_DB_PW \
       --checkpoint checkpoints.jsonl
CHAIN VALID: 16 records, last seq 16, head hash a18fc0c4…107f      (exit 0)
```

## What was built

- **`audit_events` table** (Flyway `V2__audit.sql`).
  - Every record has `seq`, `prev_hash` and `hash`.
  - The hash input is length-prefixed (`VGA1`) and cannot be read ambiguously.
  - A trigger rejects `UPDATE` and `DELETE`.
- **Single writer.** `AuditLog.append` takes `pg_advisory_xact_lock`, reads the head and inserts
  `seq + 1`, so concurrent gateways never fork the chain.
- **Events:**
  - `tool_call.denied`, `.rejected`, `.forwarded`, `.completed`;
  - `approval.requested`, `.approved`, `.rejected`, `.expired`, `.executed`;
  - `circuit.reset`;
  - `budget.redis_failure_allowed`.
- **Privacy.** Arguments are stored only as a hash (`args_hash`). A test checks that no raw value
  reaches any audit row.
- **Fail-closed.** If a decision record cannot be written, the call is rejected with
  `audit_unavailable` and never reaches the upstream.
- **Verification.** `GET /api/audit/verify` streams the chain in batches and stops at the first break.
  It reports `seq`, the reason, and the expected and actual values.
- **Checkpoints.** A scheduled job appends the chain head as one JSON line to a file, optionally
  HMAC-signed. They catch a database administrator rewriting the whole chain consistently.
- **REST API** (scope `vetogate:audit`): search with filters and paging, verify, the latest
  checkpoint, and an NDJSON export.
- **Independent CLI** (`vetogate-audit-cli`).
  - It has no Spring and no gateway code, and re-implements the hash format.
  - It verifies straight from Postgres (the password comes from an environment variable) or from an
    NDJSON export, and checks checkpoints.
  - Exit codes: 0 valid, 1 broken, 2 checkpoint mismatch, 64 usage error.
  - A gateway test verifies a gateway-written chain with the CLI.
- **UI.**
  - New "Audit" tab: a "Verify chain" button, the latest checkpoint, filters kept in the URL, and
    expandable rows that show hashes.
  - The whole UI is now in English.
  - Developer login can also grant admin/auditor scopes.
- **Demo agent.** Step 8 prints the verify result and the last five events.

## Known gaps

- **Appends are serialized.** One short transaction per record. Batching would raise throughput.
- **Verification always starts from seq 1.** Starting from the last trusted checkpoint is a later
  optimization.
- **Checkpoints stay on the local disk.** Moving them off the host is left to the operator; there is
  no built-in upload to object storage.
- **Some outcome records may be missing.** Outcome records are written after the call, so if one
  fails to write, the chain shows the call as forwarded without its result. An ERROR is logged.
- **Part of the codebase is still in Turkish.** The Phase 0–4 Javadoc, logs, gateway error messages
  and older docs are scheduled for a translation pass before Phase 6.
