# Open Policy Agent (OPA) Policy Adapter Example

Vetogate can delegate tool authorization and catalog visibility decisions to an
[Open Policy Agent (OPA)](https://www.openpolicyagent.org/) server over OPA's REST Data API while
keeping budgets, human approvals, schema pinning, PII masking, and hash-chained auditing unchanged.

The sample Rego v1 policy in [vetogate.rego](vetogate.rego) is equivalent to Vetogate's local
development YAML policy (`vetogate-gateway/src/main/resources/policy-dev.yml`).
[vetogate_test.rego](vetogate_test.rego) checks that with the same cases; CI runs it:

```bash
opa test -v docs/examples/opa
```

The unattended Docker demo gives the same result with `VETOGATE_POLICY_ENGINE=opa` against this
policy as with the YAML engine (checked on 18 December 2026 with OPA 1.23.3).

## 1. Run OPA locally

Start OPA with the sample policy on port `8181`:

```bash
opa run --server --addr :8181 docs/examples/opa/vetogate.rego
```

Verify the decision endpoint using [input-example.json](input-example.json):

```bash
curl -sS -X POST http://localhost:8181/v1/data/vetogate/decision \
  -H "Content-Type: application/json" \
  -d @docs/examples/opa/input-example.json
```

Expected response:

```json
{
  "result": {
    "effect": "allow",
    "policy_version": "2026-12-17.1",
    "reason": "Refunds over 1000 require human approval",
    "risk": "HIGH",
    "rule_id": "high-value-refund"
  }
}
```

Verify catalog visibility:

```bash
curl -sS -X POST http://localhost:8181/v1/data/vetogate/visible \
  -H "Content-Type: application/json" \
  -d '{"input":{"caller":{"agent_id":"demo-agent","on_behalf_of":"ayse","session_id":"sess-1","correlation_id":"corr-1"},"tool":"db.delete_customer"}}'
```

Expected response:

```json
{"result":false}
```

## 2. Configure Vetogate for OPA

Set `vetogate.policy.engine` to `opa` and point `vetogate.policy.opa.url` at your OPA server:

```yaml
vetogate:
  policy:
    engine: opa
    # Optional in OPA mode: if set, the YAML file is loaded only for static schema pins.
    # location: file:/etc/vetogate/pins.yml
    on-pin-change: block
    opa:
      url: http://localhost:8181
      decision-path: vetogate/decision   # POST {url}/v1/data/{decision-path}
      visible-path: vetogate/visible     # POST {url}/v1/data/{visible-path}
      timeout: 2s
      version-label: opa                 # fallback label when OPA omits policy_version
```

Equivalent environment variables:

```bash
VETOGATE_POLICY_ENGINE=opa
VETOGATE_POLICY_OPA_URL=http://localhost:8181
# Optional overrides:
# VETOGATE_POLICY_OPA_DECISION_PATH=vetogate/decision
# VETOGATE_POLICY_OPA_VISIBLE_PATH=vetogate/visible
# VETOGATE_POLICY_OPA_TIMEOUT=2s
# VETOGATE_POLICY_OPA_VERSION_LABEL=opa
```

## Contract notes

- **Fail closed:** timeouts, connection errors, non-2xx HTTP responses, undefined documents (`{}`),
  unknown `effect` or `risk` values, and malformed JSON all result in `DENY` (`HIGH` risk) for
  `tools/call` and hidden (`false`) for `tools/list`. Tool arguments are never logged on failure.
- **Risk floor:** for `allow` decisions, an omitted `risk` defaults to `MEDIUM`, and Vetogate always
  raises the risk to at least `pin_floor` (from schema pinning).
- **Audit policy version:** Vetogate prefixes OPA's returned `policy_version` (or `version-label`
  when omitted) with `opa:` in logs, approvals, and audit records.
