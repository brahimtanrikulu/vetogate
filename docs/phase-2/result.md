# Phase 2 — Result

Date: 17 December 2026. Status: **done.**
Gemini 4 Neon (`agy`, `gemini-4-neon-high`) wrote the code; the task briefs, build, tests,
review and docs were done by Claude. Gemini's first output had a single compile error
(record constructor access), fixed through feedback.

## "Done" criteria

| Criterion | Evidence |
|---|---|
| Table-driven tests: allow, deny and risk for every rule | `PolicyEngineTest` (60 rows), `PolicyLoaderTest` (28) |
| A tool whose schema changes is blocked in tests | `RugPullTest`, `RugPullHighModeTest`, `ToolPinRegistryTest` |

`./mvnw clean verify`: 124 tests, 0 failures. The demo agent was verified by hand with the `dev` profile.

## What was built

- **YAML policy** (`vetogate.policy.location`). Rules are evaluated in order and the first match
  decides; with no match the call is denied (deny-by-default). Matching: tool, agent and user
  globs + `when` conditions (`eq ne gt gte lt lte in not_in matches url_host_in`).
- **Fail-closed conditions.** If an argument is missing, has the wrong type (for example `"5000"`
  instead of a number) or the URL is malformed, the call is rejected; evaluation does not fall
  through to the next rule.
- **Risk.** LOW passes, MEDIUM is logged and passes, HIGH is rejected for now (human approval is
  Phase 3). The risk in the YAML always wins. If no risk is written it is MEDIUM; the tool's
  `destructiveHint` can raise it to HIGH, `readOnlyHint` can never lower it.
- **Visibility.** The agent sees in the list only the tools it may be allowed to call; if a hidden
  tool is called, it is treated as "no such tool".
- **SSRF allowlist.** `url_host_in`: only http/https, `user@host` is rejected, `*.domain` covers
  subdomains but covers neither the root domain nor a fake suffix (`sahtealt.izinli.org`).
- **Schema pinning.** SHA-256 of the canonical JSON of the tool's name, description, schemas and
  annotations. The expected value is `pins` in the policy or the first value seen. On change,
  `on-pin-change: block` (default, the tool drops out of the catalog) or `high` (falls to approval).
  A tool that has changed once is treated as changed for the rest of that process, even if it
  returns to its old state.
- **Policy version.** `version@sha256-first-12` (for example `2026-12-17.1@9272e28b391f`); every
  decision and log line carries it.
- **Invalid policy** (unknown field, duplicate id, broken regex, wrong type...) or a missing policy
  location stops the gateway from starting.

## Known gaps

- **The first-seen pin is in memory.** It resets if the gateway restarts; for persistence, `pins`
  must be written into the policy. It will move to Postgres in Phase 3, with admin approval for a
  changed pin.
- **The policy is not hot-reloaded**; a restart is needed for changes.
- **Conditions look only at top-level arguments** (`amount`), not nested fields (`a.b`).
- **HIGH risk is a plain rejection for now.** It will become a PENDING approval record in Phase 3.
