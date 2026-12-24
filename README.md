# EO Sentinel

**AI-assisted log monitoring and incident investigation for Spring Boot applications.**

EO Sentinel reads your application's logs from Grafana/Loki, groups errors and warnings into incidents, masks
personal data and secrets, and asks [Claude Code](https://docs.claude.com/en/docs/claude-code/overview) to
investigate the important incidents against your source code. The findings (summary, likely root cause with cited
evidence, confidence, recommended fixes and test cases) appear on a dashboard where a person reviews them.
EO Sentinel never changes the monitored application.

![Dashboard](docs/images/dashboard.png)

| Incidents (personal data masked) | AI finding with evidence and fixes |
|---|---|
| ![Incident list](docs/images/incidents.png) | ![Incident detail](docs/images/incident-detail.png) |

<sub>Screenshots show synthetic demo data from [`samples/`](samples). More in [docs/images](docs/images).</sub>

## Features

- **Log collection from Loki** through Grafana's data-source proxy, paged and chunked, with configurable limits.
- **Stack-trace stitching and parsing** for Logback output where Loki stores one entry per line.
- **Redaction before anything leaves the runner machine**: e-mails, IPs, JWTs, auth headers, secrets, phone and id
  numbers, user and session ids.
- **Incident grouping** by a stable fingerprint, with per-run counts, representative occurrences, call paths and
  **noise rules** (suppress or re-rate known noise).
- **AI investigation** with Claude Code in a sandboxed, read-only workspace: every claim must cite log or source
  evidence, results are validated against a JSON Schema, and every finding requires human review.
- **Dashboard**: start an investigation for a time window, follow its progress, browse and triage incidents
  (acknowledge, resolve, ignore), read findings, manage runner keys and users. Light and dark themes.
- **Daily investigations** started by the runner on a schedule, continuing from the previous window.
- **Security**: JWT sessions with revocation, ADMIN/VIEWER roles, hashed runner keys, rate-limited sign-in,
  optional e-mailed password reset, audit log.

## Architecture

```mermaid
flowchart LR
    LOKI[("Grafana + Loki")] --> RUNNER["Runner<br/>(Java CLI)"]
    GIT[("Git clones of<br/>the monitored app")] --> RUNNER
    RUNNER <--> CLAUDE["Claude Code<br/>(read-only tools)"]
    RUNNER -- "outbound HTTPS<br/>redacted evidence + findings" --> API["Backend<br/>(Spring Boot)"]
    API --> DB[("PostgreSQL")]
    UI["Dashboard<br/>(Angular)"] --> API
```

The **runner** runs close to your logs (for example on a laptop on the VPN) and only makes outbound calls. The
**backend** and **dashboard** ship as one Docker image. Details: [docs/architecture.md](docs/architecture.md).

## Repository layout

| Path | What |
|------|------|
| [`backend/`](backend) | Spring Boot 4 (Java 21, Gradle) REST API, Liquibase migrations |
| [`frontend/`](frontend) | Angular 21 dashboard (Angular Material, Tailwind 4, Vitest) |
| [`runner/`](runner) | Java 21 CLI that collects logs, redacts, groups and runs Claude Code |
| [`deployment/`](deployment) | Dockerfile for the combined backend + dashboard image |
| [`samples/`](samples) | Synthetic demo data: a fake Loki server, a dashboard seeder, example API payloads |
| [`docs/`](docs) | Architecture, setup guides, configuration, API, database |
| [`lab.yml`](lab.yml) | How Coditas Lab builds and runs the backend + dashboard |

## Quick start (local, about 10 minutes)

Prerequisites: **Java 21**, **Node.js 24**, **PostgreSQL 17+**, **Git**. Claude Code is only needed for the AI
analysis step. Full details: [docs/getting-started.md](docs/getting-started.md).

```bash
git clone https://github.com/anshthapliyal/eo-sentinel-oss.git
cd eo-sentinel-oss

# 1. Database (as the postgres superuser; creates a local-only role and two databases)
psql -h localhost -U postgres -f backend/dev/create-local-databases.sql

# 2. Backend on :8080 (see .env.example for every variable)
cd backend
export DB_PASSWORD=eo_sentinel                       # PowerShell: $env:DB_PASSWORD = 'eo_sentinel'
export BOOTSTRAP_ADMIN_EMAIL=admin@example.com
export BOOTSTRAP_ADMIN_PASSWORD='<choose 12+ characters>'
./gradlew bootRun                                     # Windows: .\gradlew.bat bootRun

# 3. Dashboard on :4200 (new terminal)
cd frontend && npm ci && npx ng serve
```

Open http://localhost:4200, sign in with the bootstrap admin and choose a new password. Then either:

- **Load demo data** (no Loki or Claude needed): see [samples/README.md](samples/README.md#demo-dashboard-data).
- **Run the full pipeline against synthetic logs**: start `node samples/fake-loki/server.mjs` and follow
  [docs/setup-runner.md](docs/setup-runner.md).

## Documentation

| Guide | Contents |
|-------|----------|
| [Getting started](docs/getting-started.md) | Prerequisites, local setup end to end, troubleshooting |
| [Backend setup](docs/setup-backend.md) | Build, run, test, configuration, Docker image |
| [Frontend setup](docs/setup-frontend.md) | Dev server, proxy, tests, production build |
| [Runner setup](docs/setup-runner.md) | Configuration, commands, Claude Code, scheduling, fake Loki |
| [Configuration](docs/configuration.md) | Every environment variable and runner property |
| [API](docs/api.md) | Endpoints, authentication, sample requests and responses, errors |
| [Database](docs/database.md) | Local databases, schema, migrations, demo data |
| [Deployment](docs/deployment.md) | Hosting the backend + dashboard: Docker or Coditas Lab |
| [Architecture](docs/architecture.md) | Components, flows, job states, fingerprints, security model |

## Contributing

Contributions are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) first, and report security issues as described
in [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE).

## Disclaimer

Findings are produced by an AI model from redacted excerpts and may be wrong. Treat them as hypotheses and review
them before acting. You are responsible for making sure you may send log excerpts and source code to the AI provider
you use.
