# ADR-009: Approving calls from Slack

Status: Accepted, 18 December 2026.

## Context

Approvers miss pending calls when they have to watch the approval screen. A pending call is only
useful if someone decides before it expires (15 minutes by default). The first item on the
post-MVP list is approval from Slack.

## Decisions

**1. Slack is another place to decide, not another decision engine.**
Buttons in Slack call the same `ApprovalService.approve/reject` methods as the approval screen.
So these rules apply unchanged:
- separation of duties;
- optimistic locking;
- expiry;
- the audit trail.

The decision reason records the Slack user ID (`Decided in Slack by <id>`), so the audit trail
shows that the decision came from Slack.

**2. Notifications go through one hook.**
- `ApprovalService` calls every `PendingApprovalNotifier` bean after a PENDING record is stored.
- The existing webhook and Slack are two implementations of this hook.
- Notifiers run asynchronously. A failure is logged and never blocks or fails the call.

**3. The message.**
- A Block Kit message with tool, agent, on-behalf-of user, rule, policy version and expiry, plus
  an "Open in Vetogate" link and **Approve** / **Reject** buttons.
- Arguments are left out by default (`include-arguments: false`), because Slack is outside the
  gateway's trust boundary. When enabled they are truncated and, if PII masking is on, masked.
- User-controlled text is escaped for Slack mrkdwn.

**4. Requests from Slack are verified.**
- `POST /api/slack/interactions` has its own security chain. It is not open to everyone: each
  request must pass Slack's v0 signature check, an HMAC-SHA256 over the exact raw body, with the
  timestamp inside `max-clock-skew` (5 minutes by default). The comparison takes constant time.
- A bad signature gets 401 and changes nothing.
- The chain exists only when `vetogate.slack.enabled=true`.

**5. Only mapped Slack users can decide.**
- `vetogate.slack.approvers` maps Slack user IDs to Vetogate approver names.
- An unmapped user gets an ephemeral "not an approver" reply.
- Slack display names are never trusted, because users can change them.

**6. Replies only go to Slack.**
- Outcomes and errors are posted to the interaction's `response_url`.
- To prevent server-side request forgery (SSRF), only `https://hooks.slack.com/...` (or the
  configured API base origin, used by tests) is accepted. Redirects are not followed.

## Consequences

- No Slack workspace is needed to develop or test: the tests run a local fake Slack API.
- A Slack approver needs no Vetogate token. Mapping a user in `approvers` gives that person
  approval rights, so the mapping must be handled like an access list.
- Only Slack is supported. Other chat tools can reuse `PendingApprovalNotifier` and the same
  decision path.
