# Contributing to Vetogate

Thanks for your interest. Bug reports, ideas and pull requests are welcome.

## Before you start

- For a bug, open an issue with steps to reproduce, what you expected and what happened.
- For a larger change (new feature, new module, behaviour change), open an issue first so we can
  agree on the approach before you write code.
- Security problems go through [SECURITY.md](SECURITY.md), never a public issue.

## Build and test

Requirements: Java 25, Docker (Testcontainers starts Postgres and Redis). Node is downloaded by
the build for the Angular UI.

```bash
./mvnw verify            # all modules, all tests
cd vetogate-ui && npm ci && npm run test:ci   # UI tests only
helm lint --strict deploy/helm/vetogate -f deploy/helm/vetogate/ci/test-values.yaml
```

The one-command demo is described in the [README](README.md#quick-start).

## Pull requests

- Keep a pull request to one topic. Add or update tests for every behaviour change.
- `./mvnw verify` must pass; CI runs the same build plus the Helm checks.
- Security defaults stay **deny-by-default** and **fail-closed**. A change that weakens them needs
  a clear reason in the pull request and, for design changes, an ADR in [docs/adr/](docs/adr/).
- Write code, comments, docs and commit messages in English.
- Update [CHANGELOG.md](CHANGELOG.md) under "Unreleased" for user-visible changes.

By contributing you agree that your contribution is licensed under the
[Apache License, Version 2.0](LICENSE).
