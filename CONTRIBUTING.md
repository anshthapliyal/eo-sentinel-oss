# Contributing to EO Sentinel

Thanks for your interest! Bug reports, documentation fixes and pull requests are welcome.

## Before you start

- For anything larger than a small fix, open an issue first to agree on the approach.
- Security problems: do **not** open a public issue; follow [SECURITY.md](SECURITY.md).
- Never include real logs, credentials, personal data or proprietary source code in issues, pull requests, test
  fixtures or screenshots. Use the synthetic "demo shop" data in [`samples/`](samples) as a model.

## Development setup

Follow [docs/getting-started.md](docs/getting-started.md). You need Java 21, Node.js 24 and PostgreSQL 17+.

## Making a change

1. Fork the repository and create a branch from `main`.
2. Keep the change focused. Follow the conventions in the setup guides
   ([backend](docs/setup-backend.md#conventions), [frontend](docs/setup-frontend.md#conventions),
   [runner](runner/README.md)) and in the `CLAUDE.md` files, which describe the code layout and rules.
3. Add or update tests:
   - backend: `cd backend && ./gradlew build` (real PostgreSQL, see the guide)
   - runner: `cd runner && ./gradlew build`
   - frontend: `cd frontend && npx ng test --watch=false && npx ng build --configuration production`
4. Update the documentation when behaviour, configuration or the API changes.
5. Open a pull request describing what changed and why, and how you tested it. CI runs the `backend`, `frontend`,
   `runner` and `image` workflows; all must pass.

## Rules that keep the project safe

- Anything the runner sends or writes to a workspace must go through `Redactor`. Raw logs are never stored.
- The Claude Code run keeps read-only tools (Read, Grep, Glob): no shell, edits or web.
- Runner access to source clones stays read-only (`fetch`, `rev-parse`, `ls-tree`, `show`).
- Database changes go in a **new** Liquibase changeset; never edit one that has shipped.
- The AI result schema exists twice (backend resource and runner test resource): change both together.
- Every write by a person or runner is audited; every people-facing write endpoint requires `ADMIN`.

## Commit messages

Use short, imperative subject lines ("Add noise rule screen", "Fix lease renewal on heartbeat") and explain the why
in the body when it is not obvious.

## License

By contributing you agree that your contributions are licensed under the project's [MIT License](LICENSE).
