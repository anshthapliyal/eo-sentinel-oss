# EO Sentinel (hosted app)

AI-assisted health monitoring and incident investigation for a Spring Boot application whose logs are in
Grafana/Loki. This repo holds the hosted part (a Spring Boot backend and an Angular dashboard, shipped as one
Docker image or deployed to Coditas Lab, with a Postgres database) and, in `runner/`, the runner that
collects logs and runs Claude Code (it has its own `runner/CLAUDE.md`). Architecture: `docs/architecture.md`.

## Commands

Backend (`backend/`, Java 21, Gradle wrapper):

```
./gradlew test            # needs local Postgres with database eo_sentinel_test (see README)
./gradlew build           # what CI runs
./gradlew bootRun         # port 8080; dev/bootrun-neon.ps1 runs it against the Neon branch instead
```

Gradle's daemon cannot start inside some sandboxes: run Gradle from a normal terminal.

Frontend (`frontend/`, Angular 21, Node 24):

```
npm ci
npx ng serve                       # port 4200, proxies /api and /actuator to 8080
npx ng test --watch=false          # Vitest
npx ng build --configuration production
```

## Deploy

Push to `main`. GitHub Actions runs the `backend`, `frontend`, `image` and `runner` workflows.
Hosting is described in `docs/deployment.md`: the Docker image anywhere, or Coditas Lab through `lab.yml` (it
deploys each push and does not wait for the workflows). Liquibase migrations run at start-up.

## Backend conventions

- Packages by feature under `com.eo.sentinel`: `auth`, `job`, `incident`, `finding`, `runner`, `common`,
  `config`.
- Data access is plain SQL through Spring's `JdbcClient` (no JPA). Records are used for API shapes.
- Schema changes: add a new numbered file in `src/main/resources/db/changelog/changes/` (Liquibase
  formatted SQL, `--changeset ansh-thapliyal:<id>`) and include it in `db.changelog-master.yaml`. Never edit
  a changeset that has already shipped.
- Errors: throw `ApiException` (`badRequest`, `notFound`, `conflict`, ...) with a stable UPPER_SNAKE code;
  `ApiExceptionHandler` turns it into a problem response the frontend reads with `problemMessage()`.
- Every change made by a person or runner is written to `AuditLog`.
- Two security chains (`config/SecurityConfig`):
  - `/api/runner/**` takes only `Authorization: Runner <key>` (runner API keys; only a hash is stored).
  - Everything else under `/api/**` takes a dashboard JWT. Roles are `ADMIN` and `VIEWER`. VIEWER is
    read-only: guard every write with `@PreAuthorize("hasRole('ADMIN')")`.
- Sign-in is by password, or through an OpenID Connect provider (`auth/OidcSignIn`) when the
  `OIDC_*` variables are set; then every password endpoint is off and new people become VIEWERs.
- JWTs carry a token version; bumping `users.token_version` (password change, reset, disable) signs the
  user out. `UserStore` caches users for 60 s.
- Secrets and passwords that the server generates (runner keys, user passwords) are returned once and
  stored only as hashes.
- Tests use a real Postgres database, never H2. `M1FlowIntegrationTest` is `@Transactional`, so a failed
  SQL statement aborts the rest of the test: check for conflicts before inserting instead of relying on
  catching `DuplicateKeyException`.
- `src/main/resources/schemas/investigation-result-v1.json` is the contract for Claude's analysis result.
  The runner keeps a copy in its test resources; change both together.

## Frontend conventions

- Standalone components with inline templates, signals and reactive forms; one folder per screen
  (`dashboard`, `incidents`, `jobs`, `runners`, `users`, `auth`), shared pieces in `shared/`, API and auth
  in `core/`.
- All HTTP calls go through `core/api.service.ts`; response shapes live in `core/models.ts`.
- Admin-only routes use `adminGuard` in `app.routes.ts`; hide admin controls with `auth.isAdmin()`.
- Styling: Angular Material (M3) plus Tailwind 4 utilities. Colours come from the CSS tokens in
  `src/styles.scss` (`--bg`, `--card`, `--fg`, `--muted-fg`, `--border`, `--brand-violet`, ...), which use
  `light-dark()` and switch with `html.theme-light` / `html.theme-dark` (`core/theme.service.ts`). Use the
  tokens and the existing classes (`.panel`, `.chip-*`, `table.data`, `pre.code`) rather than hard-coded
  colours, so both themes keep working.
- Screen tests live in `screens.spec.ts` and use `configure()`, `signIn()`, `render()` and
  `HttpTestingController`.

## Rules

- Secrets come from environment variables (your host's settings, or a git-ignored `.env.local`). Never commit them, and never
  print the contents of `.env.local`.
- Keep backend configuration in environment variables and runner configuration in `runner/config/`.
- Data shown in the dashboard is already redacted by the runner; do not add features that store raw logs.
