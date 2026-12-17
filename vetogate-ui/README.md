# vetogate-ui — approval screen

Angular 22 (standalone, zoneless, signals). The built files are embedded in the gateway jar
and served under `http://<gateway>/approvals/`. No separate web server is needed.

## With Maven (recommended)

`./mvnw install` in the root folder also builds this module. `frontend-maven-plugin` installs
Node into `target/node`, then runs `npm ci`, `npm run build` and `npm run test:ci` in that
order. `-DskipTests` also skips the UI tests.

## Fast development with Node

```bash
npm ci
npm run build      # output: target/ui (Maven puts it into META-INF/resources/approvals)
npm run test:ci    # Vitest, single run
```

The screen only calls `/api/...` endpoints on the same origin. Without a running gateway,
only the tests are meaningful.

## Security notes

- Agent arguments are treated as attacker-controlled. They are shown as text only;
  `innerHTML` and `bypassSecurityTrust*` are not used.
- Invisible and bidirectional control characters are made visible
  (`src/app/shared/reveal-invisible.ts`).
- The token lives in `sessionStorage` and is attached only to same-origin `/api/` requests.
- The gateway sets the CSP headers (`SecurityConfig.uiSecurity`). `inlineCritical` is off in
  the production build, because the inline `onload` code it generates does not run under
  `script-src 'self'`.
