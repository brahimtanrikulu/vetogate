# ADR-010: PII masking

Status: Accepted, 18 December 2026.

## Context

Upstream tools return personal data such as e-mail addresses, phone numbers, card numbers, IBANs
and Turkish national ID numbers. Anything a tool returns goes straight into the agent's LLM
context, and from there possibly into logs, prompts sent to third parties, or answers. Approvers
also see call arguments in the approval screen and in Slack.

## Decisions

**1. Masking happens at the gateway's edges.**
Masking is applied to:
- results returned to the agent, both from the normal forward path and from an approved call
  executed through `gateway.check_approval`;
- arguments and results shown to people: the approval API (and so the UI) and Slack messages.

Stored approval arguments stay raw, because an approved call must run with exactly the arguments
the approver approved.

**2. Detectors check the data, not just its shape.**
Built-in detectors and what each one checks:
- `email`;
- `phone`: international numbers with `+`, and Turkish mobile numbers starting with `05`;
- `card`: the Luhn checksum;
- `iban`: the ISO 13616 mod-97 check;
- `tr_id`: the national ID checksum.

Validation keeps amounts, account IDs, dates and UUIDs from being masked by mistake. Custom
detectors (`vetogate.pii.custom`) are named regular expressions that are checked at startup.
Detectors run in a fixed order, and masked spans never overlap.

**3. Two modes.**
- `PARTIAL` (default) keeps a hint for people, e.g. `o***@example.com`, `**** 1111` or
  `TR33****1326`.
- `FULL` replaces the value with `[REDACTED:<type>]`.

`vetogate.pii.tools` limits masking to tools that match glob patterns.

**4. Audit keeps the evidence.**
- `result_hash` is still computed over the original upstream result, so the hash proves what the
  upstream really returned.
- `TOOL_CALL_COMPLETED` gets a `pii_masked` count per type when something was masked. No new
  event types are added.

**5. Off by default in the library, on in the demo profiles.**
Masking changes what agents see, so a host turns it on deliberately. The demo, dev and OIDC
profiles turn it on, and the fake database now returns fabricated contact data so masking can be
seen.

## Consequences

- Detection by pattern never finds every piece of personal data (names, addresses, free text).
  It reduces exposure; it does not replace data minimization at the source.
- An agent that really needs a raw value (for example, to send an e-mail) must use a tool that
  is excluded through `vetogate.pii.tools`. That exclusion is then a policy decision someone has
  to review.
