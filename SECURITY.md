# Security policy

Vetogate is a security component, so reports are taken seriously.

## Reporting a vulnerability

Please **do not open a public issue**. Use GitHub's private vulnerability reporting instead:
open the repository's **Security** tab and choose **Report a vulnerability**.

Include the affected version or commit, the configuration involved, steps to reproduce and the
impact you expect. You will get an answer in the report thread; a fix and a coordinated
disclosure date are agreed there.

## Supported versions

The project is at an early stage. Only the latest release (currently `0.3.x`) gets security
fixes.

## Scope

In scope: bypassing policy or human approval, separation-of-duties bypass, audit chain tampering
that `verify` does not detect, authentication or authorization flaws, leaking tool arguments or
secrets, SSRF through upstream configuration.

Out of scope: the demo identity provider and demo accounts (`vetogate-demo-idp`, dev login),
which are for local demos only and must never be exposed.
