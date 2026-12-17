# Phase 3b — Result: approval screen (Angular)

Date: 18 December 2026. Status: **done**. With this part, Phase 3 is closed.
Gemini 4 Neon wrote the code; the task briefs, build, tests, review and docs were done by Claude.
Gemini's first output had two defects, both fixed through feedback:
- Invisible Unicode "tag" characters (U+E0000–E007F) and a few other invisible characters stayed hidden on screen.
- The demo agent hit the 20-second MCP client timeout, while the gateway holds the call for 30 seconds for approval.

<p>
<img src="img/approval-list.png" alt="Approval list (desktop)" width="560">
<img src="img/separation-of-duties.png" alt="Rejection of self-approval (phone)" width="200">
<img src="img/approved.png" alt="Approved request (phone)" width="200">
</p>

## Evidence

| What | How it was verified |
|---|---|
| The screen is served by the gateway under `/approvals/`, needs no token; data comes only with a token | `UiSecurityTest` (8 tests) |
| MCP (`/mcp`) and the approval API are still protected; a POST under `/approvals/` is rejected | `UiSecurityTest` |
| CSP `script-src 'self'`, `frame-ancestors 'none'`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer` | `UiSecurityTest`; 0 CSP violations in the browser console |
| Developer login is open only with `dev-login=true` and a dev key present | `DevLoginTest` (8), `ConfigValidationTest` |
| HTML in a parameter does not run, it is shown as plain text | `approval-detail.spec.ts` (`<img onerror>` does not enter the DOM) |
| Invisible and direction-changing characters are made visible and a warning appears | `reveal-invisible.spec.ts` |
| The token is added only to same-origin `/api/` requests | `auth.interceptor.spec.ts` |
| No redirect to an external site is possible through `returnUrl` | `auth.service.spec.ts`, `login.spec.ts` |

`./mvnw clean verify`: 162 Java tests + 39 UI tests (Vitest), 0 failures.

**Manual end-to-end run** (playwright-cli, phone size):
1. The demo agent requested a refund of 1500. The gateway held the request and gave the approval link.
2. The link redirected to the login page; after login the request opened directly.
3. As `ayse`, "Approve" → *"You cannot approve your own request"*.
4. As `mehmet`, approved with a reason.
5. The agent got the result with `check_approval`: `Refund made: ACC-1 1500.0`.

## What was built

- **`vetogate-ui` module (Angular 22).**
  - Technical: standalone components, zoneless, signals, Vitest.
  - The Maven `frontend-maven-plugin` installs Node into `target/`, builds and tests.
  - The output goes into the jar under `META-INF/resources/approvals/`. The gateway depends on this jar; there is no separate web server.
- **Pages:**
  - Login.
  - List: segment filter, refresh every 5 s (stops while the tab is hidden), remaining-time counter.
  - Detail: request, policy, parameters, decision and execution info. The reason is optional on approve and required on reject. Errors from ProblemDetail are shown in English: 403 separation of duties, 409 conflict, 404.
- **Look:**
  - Apple HIG + Liquid Glass pattern: glass surfaces, system colors, light and dark themes.
  - Phone first: touch targets of at least 44 px.
  - No external fonts or CDN.
- **Security:**
  - Parameters sent by the agent are treated as attacker-controlled: shown only as text, no `innerHTML`.
  - Invisible characters are written visibly, like `‮` / `\u{E0069}`. Examples: bidi, zero width, Unicode tag, variation selector.
  - The token is kept in `sessionStorage` (deleted when the tab closes). On 401 the user is logged out.
- **Gateway:**
  - A separate security chain for `/approvals/**`: GET/HEAD only, CSP headers.
  - SPA forwarding: only `/`, `/login` and UUID-shaped paths.
  - A `GET /api/ui/config` endpoint.
  - Developer login `POST /api/dev/token`: issues a 1-hour HS256 token with the `vetogate:approve` scope.
- **Demo agent:**
  - Step 5 added: refund request, approval link, then waiting for the result with `check_approval` (at most 5 min).
  - The client timeout was raised to 90 s.

## Known gaps

- **No production login.**
  - For now the screen is opened by pasting a token or (dev only) with the developer login.
  - Identity provider login with OIDC (authorization code + PKCE) is for later phases.
- **`style-src 'unsafe-inline'`.**
  - Needed because Angular adds component styles with a `<style>` tag.
  - There is no inline code on the script side (`script-src 'self'`).
  - A CSP with nonces is a later improvement.
- **The packaged gateway jar does not start Docker Compose itself.** Spring Boot does not put the `spring-boot-docker-compose` dependency in the fat jar. When running from the jar, the Postgres address must be given with `VETOGATE_DB_*`; there is no problem with `spring-boot:run`.
- **Very large integers.** Parameter values beyond the JavaScript number limit (2^53) may be rounded. Amount fields do not approach this limit; noted anyway.
- **No real-time notification.** The screen refreshes every 5 seconds; no SSE/WebSocket.
- **Build time.** The first build downloads Node. Every `mvnw verify` builds and tests Angular, which adds about 1.5 min.
