# ADR-008: OIDC sign-in for approvers

Status: Accepted, 18 December 2026.

## Context

Until now an approver gets into the approval screen in one of two ways:
- **Dev login**: `POST /api/dev/token` signs an HS256 token for any username. It is for local
  development only and is switched off in production.
- **Token paste**: the approver copies a JWT from somewhere else and pastes it.

Neither works for a real installation. Approvers must sign in through the organization's identity
provider (IdP). The gateway already checks production tokens with Spring Boot's standard resource
server properties, so the open part is how the browser gets such a token.

Options:
- **A. The browser runs Authorization Code + PKCE itself** as an OAuth 2.0 public client. It sends
  the access token as a bearer token, the same way the existing UI does.
- **B. Backend for frontend.** The gateway becomes an OAuth2 client with a server-side session and
  sends a cookie to the browser. Tokens never reach JavaScript. In exchange, the gateway takes on
  sessions, CSRF protection and a second authentication model next to the stateless bearer API
  that agents use.
- **C. Hand-written OIDC code** for each IdP. Rejected.

**A** is chosen. The API stays stateless and bearer-only, with one model for agents and approvers.
The UI already keeps the token in `sessionStorage` behind a strict CSP (`script-src 'self'`).
B can be added later if a deployment requires that tokens never reach JavaScript.

## Decisions

**1. The UI learns about the IdP from `GET /api/ui/config`.**
- Settings: `vetogate.ui.oidc.issuer`, `vetogate.ui.oidc.client-id` and `vetogate.ui.oidc.scope`.
  The scope defaults to `openid vetogate:approve vetogate:audit`.
- The endpoint returns `{"devLogin": …, "oidc": {issuer, clientId, scope} | null}`.
- Issuer and client ID must be set together. The issuer must be an absolute http(s) URL;
  otherwise startup fails.

**2. Authorization Code with PKCE (S256), public client.**
- The redirect URI is `<gateway>/approvals/callback`.
- Before redirecting, the UI checks the discovery document:
  - its issuer must match the configured issuer;
  - the authorize and token endpoints must be on the issuer's origin;
  - S256 must be supported.
- `state`, `nonce` and the code verifier are kept in `sessionStorage`. They are removed on the
  first callback attempt and expire after 10 minutes.
- The access token is stored and sent exactly like the tokens from dev login or token paste.
- The ID token is not used for authorization. The gateway checks the access token's signature,
  issuer, audience and scopes.

**3. The CSP opens only the IdP origin.**
`connect-src` becomes `'self' <issuer origin>` when OIDC is configured; nothing else changes.

**4. Permissions are still scopes.**
`vetogate:approve`, `vetogate:audit` and `vetogate:admin` must appear in the access token's `scope`
(or `scp`) claim. Mapping the organization's groups to these scopes is the IdP's job.

**5. Local demo IdP built with Spring Authorization Server.**
- A new module, `vetogate-demo-idp`, makes the flow runnable on one machine without a third-party
  product.
- Clients:
  - `vetogate-ui`: public client, PKCE required, no consent screen.
  - `demo-agent`: client credentials.
- Two demo users: `mehmet` (approve, audit, admin) and `ayse` (approve only).
- A token customizer sets `aud=vetogate` and narrows the requested scopes to the user's own
  rights. It also adds `on_behalf_of` to the demo agent's token.
- The issuer is fixed (`http://localhost:9000`), so tokens fetched inside Docker carry the same
  issuer the browser sees. The gateway reads keys from the container address via `jwk-set-uri`
  and still checks the issuer.
- All of its credentials are public demo values. It is not a product component.

**6. The demo agent can use client credentials.**
- When `vetogate.demo.token-uri` is set, the agent fetches its token from the IdP instead of
  signing one.
- The OIDC overlay (`compose.oidc.yaml`) uses this mode, with the agent running as `demo-agent`
  on behalf of `ayse`.
- Unattended `auto-decide` still needs dev login, so the CI demo keeps the HS256 profile.

## Consequences

- Production deployments set `spring.security.oauth2.resourceserver.jwt.issuer-uri` or
  `jwk-set-uri`, `audiences`, and `vetogate.ui.oidc.*`. Dev login stays off.
- **Session renewal (added 19 December 2026).** There are no refresh tokens; many identity
  providers do not give them to public browser clients. When an SSO token expires or the API
  answers 401, the login page sends the browser once to the IdP with `prompt=none`. If the IdP
  session is still open, the approver lands back on the same page with a new token and sees no
  IdP page. If not, the IdP answers `login_required` and the login page says "Your session has
  ended". The renewal request is used up on the first try, so a failure cannot loop. Tokens pasted
  by hand are never renewed.
- **Sign-out (added 19 December 2026)** also ends the IdP session with OpenID Connect
  RP-initiated logout: the browser goes to the discovery document's `end_session_endpoint` with
  `id_token_hint`, `client_id` and `post_logout_redirect_uri` (`/approvals/login`). The IdP must
  allow that redirect URI. Without an end-session endpoint or an ID token, sign-out stays local.
  An end-session endpoint on another origin than the issuer is ignored.
- The demo IdP lets `prompt=none` authorization requests reach the authorization endpoint without a
  session. Spring Security 7.2 runs the authorization filter before that endpoint, so otherwise the
  request was sent to the login page instead of returning `login_required`.
