# ADR-011: Open Policy Agent adapter

Status: Accepted, 18 December 2026.

## Context

The built-in YAML policy (ADR-002, Phase 2) works for one team. Organizations that already use
Open Policy Agent (OPA) want their gateway rules in Rego, next to their other policies, with
their own review and bundle distribution.

## Decisions

**1. One interface, two engines.**
- `PolicyDecider` covers what the gateway needs: `evaluate`, `isVisible`, `policyVersion` and `pins`.
- The YAML `PolicyEngine` implements it unchanged.
- `OpaPolicyDecider` asks a running OPA server through its REST Data API.
- The engine is chosen with `vetogate.policy.engine: yaml | opa`. The rest of the pipeline is the
  same for both: budget, approvals, audit and schema pins.

**2. Input and output.**
- `POST {url}/v1/data/{decision-path}` (default `vetogate/decision`) with this input:
  - `caller` (agent, on-behalf-of user, session, correlation ID);
  - `tool`;
  - `arguments`;
  - `annotations`;
  - `pin_floor`.
- Expected result: `{effect, risk, rule_id, reason, policy_version}`.
- Visibility in `tools/list` comes from `{visible-path}` (default `vetogate/visible`). It must be
  exactly `true`.

**3. Fail closed.**
These all mean deny with HIGH risk:
- a timeout (default 2 s);
- a connection error;
- a non-2xx status;
- an undefined document (`{}`);
- an unknown effect or risk value;
- malformed JSON.

A tool whose visibility cannot be decided is hidden.

**4. The gateway still has the last word on risk.**
- An `allow` without a risk means MEDIUM.
- A risk is never lowered below the schema pin floor.

**5. Versions are traceable.**
- Audit events record `opa:<policy_version>` (or `opa:<version-label>`), so a decision can be
  traced back to a Rego bundle revision.
- Static schema pins can still come from a YAML file (`vetogate.policy.location`). That file is
  optional in OPA mode.

## Consequences

- OPA is not bundled or started by Vetogate; operators run it next to the gateway.
- An example policy that matches the dev YAML policy is in `docs/examples/opa/`.
- The tests use a local fake OPA server. The example Rego file has not been run against a real
  OPA binary in this repository yet.
- Every call adds one HTTP round trip to OPA, and `tools/list` adds one per tool.
