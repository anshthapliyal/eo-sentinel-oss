# Architecture

EO Sentinel watches the logs of a Spring Boot application (the *monitored application*), groups errors and
warnings into incidents, and asks Claude Code to investigate the important ones against the application's source.
People review the findings on a dashboard. Nothing is changed in the monitored application: every finding is a
hypothesis that a person must review.

## Components

```mermaid
flowchart LR
    subgraph net["Network that can reach the monitored application (e.g. over VPN)"]
        LOKI[("Grafana + Loki\nlogs of the monitored app")]
        GIT[("Local Git clones\nof the monitored app\n(read-only)")]
        RUNNER["Runner\n(Java 21 CLI, runner/)"]
        CLAUDE["Claude Code CLI\n(headless, read-only tools)"]
        RUNNER -- "query_range via Grafana\ndata-source proxy" --> LOKI
        RUNNER -- "git fetch / show / ls-tree" --> GIT
        RUNNER -- "workspace with redacted\nevidence + source" --> CLAUDE
    end
    subgraph host["Hosted (e.g. Render + Neon)"]
        API["Backend\nSpring Boot 4 (backend/)"]
        UI["Dashboard\nAngular 21 (frontend/)\nserved by the backend"]
        DB[("PostgreSQL\nLiquibase-managed")]
        UI -- "/api, JWT" --> API
        API --> DB
    end
    RUNNER -- "outbound HTTPS only\nAuthorization: Runner <key>" --> API
    USER(("Admin / Viewer")) --> UI
```

| Component | Where | What it does |
|-----------|-------|--------------|
| **Backend** (`backend/`) | Hosted | REST API, authentication (JWT for people, API keys for runners), job queue with leases, incident store, findings store, audit log. Serves the built dashboard as static files. |
| **Dashboard** (`frontend/`) | Browser | Sign-in, dashboard, start an investigation, job progress, incidents with AI findings, runner keys, users. |
| **Runner** (`runner/`) | A machine that can reach Grafana/Loki | Polls the backend for jobs, reads logs from Loki, stitches and parses them, **redacts** personal data and secrets, groups events into incidents, gathers relevant source files from local clones, writes a workspace, runs Claude Code on it and submits the validated result. |
| **PostgreSQL** | Hosted | All state. Schema in `backend/src/main/resources/db/changelog`. |

The runner only makes outbound calls, so the backend never needs network access to the monitored application, and
logs and source code never leave the runner machine except as redacted, size-capped excerpts.

## Investigation flow

```mermaid
sequenceDiagram
    actor Admin
    participant UI as Dashboard
    participant API as Backend
    participant R as Runner
    participant L as Grafana/Loki
    participant C as Claude Code
    Admin->>UI: Investigate (environment, time window)
    UI->>API: POST /api/jobs
    API-->>UI: job PENDING
    R->>API: GET /api/runner/jobs/next
    API-->>R: job CLAIMED (5-minute lease)
    R->>API: POST .../heartbeat (COLLECTING)
    R->>L: query_range, paged, chunked by day
    R->>R: stitch, parse, redact, group, fingerprint, collect source
    R->>API: POST .../occurrences (grouped, redacted evidence)
    API-->>R: READY_FOR_REVIEW + incident fingerprints
    R->>API: POST .../analysis/start (ANALYSING)
    R->>C: claude -p (Read/Grep/Glob only, JSON schema)
    C-->>R: investigation-result.json
    R->>R: validate against schema and evidence ids
    R->>API: POST .../complete (findings)
    API-->>R: COMPLETED
    Admin->>UI: review incidents and findings, set status
```

### Job states

`PENDING → CLAIMED → COLLECTING → READY_FOR_REVIEW → ANALYSING → COMPLETED`, plus `FAILED` and `CANCELLED`.

- A runner holds a job under a **lease** of five minutes, renewed by heartbeats. A runner that disappears loses the
  lease and the job is retried, up to `max_attempts` (3).
- A failed collection goes back to `PENDING` until the attempts run out, then `FAILED`. A failed analysis goes back
  to `READY_FOR_REVIEW`.
- Runner write calls (`occurrences`, `complete`, `fail`) require an `Idempotency-Key` header; a retry with the same
  key returns the stored answer.
- **Daily jobs**: `eo-runner daily` (run by a scheduler on the runner machine, because a free hosted service sleeps
  when idle) asks the backend for today's `DAILY` job. Its window continues from the previous daily job (at most
  three days back). The daily date uses the `Asia/Kolkata` time zone (`JobService.DAILY_ZONE`).

## Incidents and fingerprints

An incident is a group of log events with the same **fingerprint**: a SHA-256 of the environment, level, exception
type, logger, normalised message (UUIDs, hex ids, quoted strings and numbers replaced by `<UUID>`, `<HEX>`, `<STR>`
and `<N>`) and the first application stack frame (`Class.method`, without a line number, so a fingerprint
survives unrelated edits). Every job adds per-job counts (`incident_job_stats`) and up to five representative
occurrences per group.

**Noise rules** (`noise_rules` table) match on exception type, logger or message regex and either suppress an
incident or set its severity. Two examples ship in the baseline migration: expired JWTs are suppressed, and the
"Product <N> has no price" warning is set to LOW.

## AI analysis

The runner writes a workspace per job (`runner/workspaces/<jobId>/`): `CLAUDE.md` with the rules, `prompt.md`,
`job.json`, `incidents.json`, redacted log excerpts (`evidence/L<n>.txt`), relevant source files at the deployed
commit (`source/`, listed in `source/index.json` with their `S<n>` ids), and the result schema (`schema.json`). Claude Code runs headless with **read-only tools** (Read, Grep, Glob; no
shell, no edits, no web) and must answer with JSON that matches
[`investigation-result-v1.json`](../backend/src/main/resources/schemas/investigation-result-v1.json):

- every claim cites evidence ids (`L…`, `S…`) that exist in the workspace;
- `confidence` is `HIGH`, `MEDIUM`, `LOW` or `INSUFFICIENT_EVIDENCE`;
- `requiresHumanReview` is always `true`.

The runner validates the result (schema and evidence ids) before submitting it; the backend validates it again.
A person can also open the workspace in an interactive Claude Code session and submit with `eo-runner submit`.

## Security and privacy

- **People** sign in with e-mail and password (bcrypt). The backend issues a signed JWT (valid 8 hours); a per-user token version
  ends all sessions on password change, reset or disable. Roles: `ADMIN` (everything) and `VIEWER` (read-only).
  The first administrator is created from `BOOTSTRAP_ADMIN_*` only while the users table is empty, and must change
  the password at first sign-in. Sign-in attempts are rate limited.
- **Runners** authenticate with `Authorization: Runner <key>`. Keys are shown once and stored only as SHA-256 hashes;
  an administrator can revoke them.
- **Redaction** (`runner/.../sanitise/Redactor.java`) masks e-mail addresses, IP addresses, JWTs, authorization
  headers, bearer tokens, `password=`/`secret=`/`token=`/`apiKey=` values, PEM blocks, phone and 12-digit id
  numbers, and `userId`/`sessionId` values before anything is written to a workspace or sent to the backend. Counts
  per type are recorded on the job. Raw logs are never stored.
- Password-reset links are single-use, expire after 30 minutes, and only their hash is stored. Mail is optional.
- Every change by a person or a runner is written to `audit_logs`.

## Technology

| Layer | Stack |
|-------|-------|
| Backend | Java 21, Spring Boot 4.1 (Web MVC, Security, OAuth2 resource server for JWT, JDBC with `JdbcClient`, Liquibase, Mail, Actuator), PostgreSQL 17+ |
| Frontend | Angular 21 (standalone components, signals), Angular Material 3, Tailwind CSS 4, Vitest |
| Runner | Java 21, Spring Boot 4.1 (no web server), picocli, Java `HttpClient`, Git CLI, Claude Code CLI |
| Delivery | One Docker image (`deployment/Dockerfile`), Render Blueprint (`render.yaml`), GitHub Actions |
