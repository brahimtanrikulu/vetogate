# ADR-014: Plain-language approval screen

- Status: accepted
- Date: 19 December 2026

## Context

The people who approve risky tool calls are support leads, finance staff and operators, not the
developers who wired up the agents. The first approval screen mirrored the data model: catalog tool
names in code font, rule IDs, session and correlation IDs, raw JSON arguments, five status filters
and a login page with a JWT paste box. In the demo, the prompt-injected refund (5,000 to ACC-9) gave
the approver no hint that the agent had just read an untrusted support ticket.

## Decision

1. **Presentation settings, separate from policy.** `vetogate.approval.display` describes each tool
   for people: a sentence template with `{argument}` placeholders, a short label, the approve button
   text, labelled fields with a `text`, `number` or `money` format, and `untrusted-content` for tools
   whose output can carry outside text (tickets, e-mails, web pages). Agents get display names. The
   policy engine never reads these settings, so a wrong template can mislead a reader but cannot
   change a decision. Without settings the UI derives readable names from tool and argument names.
2. **Context for approvers.** `GET /api/approvals/{id}/context` returns the description of the rule
   that asked for approval and up to 20 earlier calls of the same gateway session, oldest first.
   Approvers usually lack the audit scope, so each earlier call carries only the tool, the time and
   the outcome (ran, blocked, stopped, held for approval); never arguments or results. The response
   flags when an earlier call used an `untrusted-content` tool, and the screen then shows a
   "Look closely" warning. The query goes through `AuditLog`, keeping `AuditRepository` private to
   the audit package.
3. **Sessions mean conversations.** The value is only as good as the session ID (ADR-003). Agents
   should send one `X-Gateway-Session` (or `sid` claim) per conversation; the demo agent now does.
   Without it every call is its own session and the earlier-calls list stays empty.
4. **Sign-in without passwords in Vetogate.** Production sign-in is the company identity provider
   (OIDC, ADR-008). The raw JWT paste box is removed. Demo sign-in remains a no-password person
   picker behind `vetogate.security.dev-login=true`, labelled as demo only.

## Consequences

- One more setting to maintain per tool; missing entries degrade to generic but readable text.
- The warning is a heuristic: it shows that outside content was read, not that it was malicious.
- The context endpoint widens what an approver can learn about a session to tool names and
  times. Tenancy rules apply as for approvals.
