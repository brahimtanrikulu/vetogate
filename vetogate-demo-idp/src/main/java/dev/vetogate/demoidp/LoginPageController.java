package dev.vetogate.demoidp;

import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.util.HtmlUtils;

/**
 * Sign-in page of the demo identity provider ({@code GET /login}).
 * <p>
 * Stands in for a company sign-in page (Microsoft Entra ID, Okta, Keycloak, Google Workspace). The
 * password is checked here, never by Vetogate. The page lists the public demo accounts because this
 * provider exists only for local demos.
 */
@Controller
class LoginPageController {

    @GetMapping(value = "/login", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    String login(
            CsrfToken csrf,
            @RequestParam(required = false) String error,
            @RequestParam(required = false) String logout) {
        String message = "";
        if (error != null) {
            message = "<p class=\"msg msg--error\" role=\"alert\">Wrong username or password.</p>";
        }
        else if (logout != null) {
            message = "<p class=\"msg\" role=\"status\">You are signed out.</p>";
        }
        return PAGE
                .replace("{{message}}", message)
                .replace("{{csrfName}}", HtmlUtils.htmlEscape(csrf.getParameterName()))
                .replace("{{csrfToken}}", HtmlUtils.htmlEscape(csrf.getToken()));
    }

    private static final String PAGE = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Sign in · Example Corp</title>
            <style>
              :root { color-scheme: light dark; --accent: #0a66d8; --bg: #f2f4f8; --card: #fff;
                      --text: #1c1c1e; --muted: #6b6b70; --line: #d9dbe1; }
              @media (prefers-color-scheme: dark) {
                :root { --bg: #111214; --card: #1c1d20; --text: #f2f2f4; --muted: #a1a1a8; --line: #34353a;
                        --accent: #3b8cf0; }
              }
              * { box-sizing: border-box; }
              body { margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 24px;
                     background: var(--bg); color: var(--text);
                     font: 16px/1.45 Inter, "Segoe UI", system-ui, -apple-system, sans-serif; }
              main { width: 100%; max-width: 380px; }
              .card { background: var(--card); border: 1px solid var(--line); border-radius: 18px;
                      padding: 28px 24px; box-shadow: 0 10px 30px rgba(0,0,0,.06); }
              .brand { display: flex; align-items: center; gap: 10px; font-weight: 650; margin-bottom: 18px; }
              .logo { width: 30px; height: 30px; border-radius: 8px; background: var(--accent); color: #fff;
                      display: grid; place-items: center; font-size: 15px; }
              h1 { font-size: 22px; margin: 0 0 4px; }
              .sub { color: var(--muted); margin: 0 0 20px; font-size: 15px; }
              label { display: block; font-size: 14px; font-weight: 600; margin: 14px 0 6px; }
              input { width: 100%; padding: 12px 14px; font: inherit; color: inherit; background: transparent;
                      border: 1px solid var(--line); border-radius: 11px; }
              input:focus { outline: 2px solid var(--accent); outline-offset: 1px; border-color: transparent; }
              button { width: 100%; margin-top: 20px; padding: 13px; border: 0; border-radius: 12px;
                       background: var(--accent); color: #fff; font: inherit; font-weight: 600; cursor: pointer; }
              .msg { margin: 0 0 8px; padding: 10px 12px; border-radius: 10px; font-size: 14px;
                     background: rgba(10,102,216,.1); }
              .msg--error { background: rgba(215,0,21,.1); color: #c00015; }
              .demo { margin-top: 16px; padding: 14px 16px; border: 1px dashed var(--line); border-radius: 14px;
                      font-size: 14px; color: var(--muted); }
              .demo strong { color: var(--text); }
              .demo ul { margin: 6px 0 0; padding-left: 18px; }
              code { font-family: ui-monospace, Consolas, monospace; color: var(--text); }
            </style>
            </head>
            <body>
            <main>
              <div class="card">
                <div class="brand"><span class="logo" aria-hidden="true">E</span>Example Corp</div>
                <h1>Sign in</h1>
                <p class="sub">Use your company account to continue to Vetogate Approvals.</p>
                {{message}}
                <form method="post" action="/login">
                  <label for="username">Username</label>
                  <input id="username" name="username" autocomplete="username" autofocus required>
                  <label for="password">Password</label>
                  <input id="password" name="password" type="password" autocomplete="current-password" required>
                  <input type="hidden" name="{{csrfName}}" value="{{csrfToken}}">
                  <button type="submit">Sign in</button>
                </form>
              </div>
              <div class="demo">
                <strong>Demo sign-in page.</strong> In a real setup this is your company's sign-in
                (Microsoft Entra ID, Okta, Google Workspace). Demo accounts:
                <ul>
                  <li><code>mehmet</code> / <code>mehmet</code>: approver and auditor</li>
                  <li><code>ayse</code> / <code>ayse</code>: approver (the assistant works for ayse)</li>
                </ul>
              </div>
            </main>
            </body>
            </html>
            """;
}
