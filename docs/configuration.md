# Configuration

No secret is stored in this repository. The backend reads environment variables; the runner reads two git-ignored
files in `runner/config/`. Examples: [`.env.example`](../.env.example),
[`runner/config/runner.example.yml`](../runner/config/runner.example.yml),
[`runner/config/runner-secrets.example.properties`](../runner/config/runner-secrets.example.properties).

## Backend

| Variable | Required | Default | Description |
|----------|----------|---------|-------------|
| `DB_URL` | yes (non-local) | `jdbc:postgresql://localhost:5432/eo_sentinel` | JDBC URL. Hosted Postgres such as Neon needs `?sslmode=require`; use a direct (non-pooled) endpoint for Liquibase. |
| `DB_USERNAME` | yes (non-local) | `eo_sentinel` | Database user |
| `DB_PASSWORD` | yes | empty | Database password (**secret**) |
| `JWT_SECRET` | recommended | random per start | Signs dashboard sessions; at least 32 characters (**secret**). Without it every restart signs everyone out. Generate with `openssl rand -base64 48`. |
| `BOOTSTRAP_ADMIN_EMAIL` | first start | empty | First administrator, created only while the `users` table is empty |
| `BOOTSTRAP_ADMIN_PASSWORD` | first start | empty | Its temporary password, 12+ characters (**secret**); must be changed at first sign-in. Remove it afterwards. |
| `PUBLIC_URL` | for e-mail | `http://localhost:8080` | Address people use to open the dashboard; password-reset links start with it |
| `OIDC_ISSUER`, `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | no | empty | Single sign-on; all three turn it on and password sign-in off (the last is a **secret**). See [deployment.md](deployment.md#single-sign-on-optional) |
| `OIDC_EMAIL_DOMAIN` | with single sign-on | empty | Only verified addresses in this domain get in |
| `OIDC_PROVIDER_NAME` | no | `single sign-on` | Name on the sign-in button |
| `MAIL_FROM` | for e-mail | empty | Sender address for password-reset e-mails |
| `SPRING_MAIL_HOST` | for e-mail | empty | SMTP host. Without it and `MAIL_FROM`, reset requests are accepted but nothing is sent. |
| `SPRING_MAIL_PORT` | for e-mail | — | SMTP port (STARTTLS) |
| `SPRING_MAIL_USERNAME` / `SPRING_MAIL_PASSWORD` | for e-mail | empty | SMTP login (**secret**) |
| `PORT` | no | `8080` | HTTP port (set by most hosts) |

Backend tests read `TEST_DB_URL`, `TEST_DB_USERNAME` and `TEST_DB_PASSWORD` (defaults: local `eo_sentinel_test`
as `eo_sentinel`/`eo_sentinel`).

Settings stored in the database rather than in variables: environments and their Loki selectors
(`environments`), noise rules (`noise_rules`), retention (`system_settings`). See [database.md](database.md).

## Runner

The runner merges, in order: `runner/src/main/resources/application.yml` (defaults), `config/runner.yml`,
`config/runner-secrets.properties` (both relative to `EO_SENTINEL_HOME`, default the current folder). Any property
can also be set as an environment variable using Spring's relaxed binding (for example
`RUNNER_GRAFANA_BASE_URL`) or as `--runner.grafana.base-url=...` on the command line.

| Property | Default | Description |
|----------|---------|-------------|
| `runner.backend.base-url` | `${EO_SENTINEL_URL:http://localhost:8080}` | EO Sentinel backend |
| `runner.backend.api-key` | empty | Runner key from the dashboard (**secret**, put it in `runner-secrets.properties`) |
| `runner.backend.timeout-seconds` | `30` | HTTP timeout to the backend |
| `runner.grafana.base-url` | `http://localhost:3000` | Grafana that proxies the Loki data source |
| `runner.grafana.token` | empty | Grafana service-account token, Viewer role (**secret**) |
| `runner.grafana.datasource-uid` | `loki` | Uid of the Loki data source in Grafana |
| `runner.grafana.page-size` / `max-lines` / `max-bytes` / `chunk-hours` | `5000` / `200000` / `52428800` / `24` | Paging and limits for one job |
| `runner.source.app-package` | `com.example.shop` | Root Java package of the monitored application: finds application stack frames and source files |
| `runner.source.repositories.<name>.path` / `.branch` | `./repositories/backend`, `main` | Local clones to read source from (read-only), and the deployed branch |
| `runner.source.info-url` | empty | Optional `/actuator/info` URL of the monitored application that reports the deployed commit |
| `runner.source.max-files` / `max-total-bytes` / `max-file-bytes` | `40` / `409600` / `65536` | Source context limits |
| `runner.paths.home` / `workspaces` | `.` / `./workspaces` | Runner home and job workspaces |
| `runner.claude.executable` | `claude` | Claude Code CLI to run |
| `runner.claude.timeout-minutes` / `max-incidents` | `15` / `15` | Analysis limits |
| `runner.claude.extra-args` | `[]` | Extra CLI arguments (for example a model choice) |
| `runner.daemon.poll-seconds` / `idle-poll-seconds` / `heartbeat-seconds` | `30` / `120` / `45` | Polling and lease renewal |
| `runner.daemon.auto-analyse` | `true` | Analyse each job right after collecting it |
| `runner.daemon.analysis-retry-minutes` / `analysis-max-attempts` | `30` / `4` | Retries of a failed analysis |
| `runner.daily.attempts` / `retry-minutes` | `4` / `60` | Retries of the `daily` command |
| `runner.daily.wake-minutes` / `wake-check-seconds` | `5` / `10` | Waiting for a sleeping backend to start |
| `EO_SENTINEL_HOME` (env) | current folder | Where `config/`, `workspaces/` and `logs/` live |
| `EO_SENTINEL_URL` (env) | `http://localhost:8080` | Shortcut for `runner.backend.base-url` |

## Frontend

None. The dashboard calls the API on its own origin; in development `frontend/proxy.conf.json` forwards `/api` and
`/actuator` to `http://localhost:8080`.

## Hosting

Set the backend variables above on your host. On Coditas Lab, `lab.yml` declares them and `deployment/lab-start.sh`
derives the `DB_*` values from `DATABASE_URL`. See [deployment.md](deployment.md).
