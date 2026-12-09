# Getting started

This guide takes a fresh clone to a working local setup: database, backend, dashboard, demo data and, optionally,
the runner against synthetic logs. Every value used here is a local placeholder; choose your own for anything
that is not on your machine.

## Prerequisites

| Tool | Version | Used for |
|------|---------|----------|
| Java (JDK) | 21 | backend and runner (the Gradle wrapper downloads Gradle itself) |
| Node.js / npm | 24 / 11 | dashboard, fake Loki, demo seeder |
| PostgreSQL | 17 or newer | backend database (local install or a container) |
| Git | any recent | runner source context |
| Claude Code CLI | current | optional: only for the AI analysis step (`npm install -g @anthropic-ai/claude-code`, then `claude` and `/login`) |
| Docker | optional | building the production image |

Commands below are shown for bash. On Windows PowerShell use `.\gradlew.bat` instead of `./gradlew` and
`$env:NAME = 'value'` instead of `export NAME=value`.

## 1. Create the databases

As the PostgreSQL superuser:

```bash
psql -h localhost -U postgres -f backend/dev/create-local-databases.sql
```

This creates the role `eo_sentinel` (password `eo_sentinel`, **local use only**) and the databases `eo_sentinel`
(the app) and `eo_sentinel_test` (the backend tests). With Docker instead of a local install:

```bash
docker run -d --name eo-sentinel-db -p 5432:5432 -e POSTGRES_USER=eo_sentinel -e POSTGRES_PASSWORD=eo_sentinel \
  -e POSTGRES_DB=eo_sentinel postgres:17
docker exec eo-sentinel-db createdb -U eo_sentinel eo_sentinel_test
```

## 2. Configure and start the backend

Copy `.env.example` to `.env.local` (git-ignored) and fill it in, or export the variables directly. The minimum for
local use:

```bash
export DB_PASSWORD=eo_sentinel
export BOOTSTRAP_ADMIN_EMAIL=admin@example.com
export BOOTSTRAP_ADMIN_PASSWORD='<choose at least 12 characters>'
export JWT_SECRET="$(openssl rand -base64 48)"   # optional locally; without it sessions end on restart
```

To load a filled-in `.env.local` into the current shell:

```bash
set -a; . ./.env.local; set +a                                     # bash / zsh
```

```powershell
Get-Content .env.local | Where-Object { $_ -match '^[A-Z_]+=' } | ForEach-Object { $k, $v = $_ -split '=', 2; Set-Item "env:$k" $v }
```

Start it (Liquibase creates the schema on first start):

```bash
cd backend
./gradlew bootRun
```

Check: `curl http://localhost:8080/actuator/health` returns `{"status":"UP"}`, and
`curl -i http://localhost:8080/api/jobs` returns `401`.

## 3. Start the dashboard

```bash
cd frontend
npm ci
npx ng serve
```

Open http://localhost:4200. Sign in with `BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD`; you are asked to
choose a new password. The bootstrap variables are only used while the users table is empty, so you can unset them
afterwards.

## 4. Load demo data

With the backend running and the new admin password:

```bash
EO_URL=http://localhost:8080 EO_EMAIL=admin@example.com EO_PASSWORD='<your new password>' \
  node samples/demo-data/seed.mjs
```

Refresh the dashboard: you should see completed, ready-for-review and failed investigations, incidents of every
severity, AI findings with evidence and recommendations, and triage history. See [samples/README.md](../samples/README.md).

## 5. Optional: run the runner against synthetic logs

1. Start the fake Loki: `node samples/fake-loki/server.mjs` (port 3100).
2. On the dashboard, **Runners**, create a runner key (it is shown once).
3. Configure and run the runner as described in [setup-runner.md](setup-runner.md#try-it-with-the-fake-loki).
4. On the dashboard, **Investigate**, pick a window in the last few hours and start it. The runner collects,
   groups and (if Claude Code is installed and signed in) analyses it.

## Troubleshooting

| Symptom | Cause and fix |
|---------|---------------|
| Backend fails with `password authentication failed for user "eo_sentinel"` | `DB_PASSWORD` is not set in the shell that runs Gradle. |
| Backend tests fail to connect | Create `eo_sentinel_test` (step 1) or set `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD`. |
| `Unable to establish loopback connection` from Gradle | Some sandboxed shells block local sockets; run Gradle from a normal terminal. |
| No admin account / cannot sign in | `BOOTSTRAP_ADMIN_EMAIL` and `BOOTSTRAP_ADMIN_PASSWORD` (12+ characters) must be set on the **first** start with an empty `users` table. |
| Signed out after every backend restart | Set `JWT_SECRET` (32+ characters). |
| Seeder says another pending job was claimed first | A runner is polling the same backend, or older pending jobs exist: stop the runner, cancel pending jobs, retry. |
| `eo-runner analyze` fails with a sign-in message | Run `claude`, then `/login`, in a terminal on the runner machine. |
