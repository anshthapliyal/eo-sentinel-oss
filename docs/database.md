# Database

PostgreSQL 17 or newer. The schema is created and upgraded by **Liquibase** when the backend starts; there is no
separate migration step.

## Local databases

```bash
psql -h localhost -U postgres -f backend/dev/create-local-databases.sql
```

[`create-local-databases.sql`](../backend/dev/create-local-databases.sql) creates, if missing:

| Object | Purpose |
|--------|---------|
| role `eo_sentinel` (password `eo_sentinel`) | Local development only; never reuse these credentials |
| database `eo_sentinel` | The app (`DB_URL` default) |
| database `eo_sentinel_test` | Backend tests (`TEST_DB_URL` default) |

Hosted (for example Neon): create a database, then set `DB_URL` (`jdbc:postgresql://<host>/<db>?sslmode=require`,
direct endpoint), `DB_USERNAME` and `DB_PASSWORD`. Liquibase runs on the first start.

## Migrations

Master changelog: [`backend/src/main/resources/db/changelog/db.changelog-master.yaml`](../backend/src/main/resources/db/changelog/db.changelog-master.yaml).

| Changeset file | What it does |
|----------------|--------------|
| `001-baseline.yaml` | `system_settings` (retention settings) |
| `002-m1-core.sql` | users, environments (seeds `UAT`), runners, investigation jobs and events, idempotency keys, incidents, per-job stats, occurrences, status history, findings, suggested fixes, noise rules (two examples), audit log |
| `003-password-reset.sql` | single-use password-reset tokens (hashes only) |
| `004-finding-confidence.sql` | widens `confidence` for `INSUFFICIENT_EVIDENCE` and constrains its values |
| `005-daily-time.sql` | sets the `UAT` daily collection time |

To change the schema, add a new numbered file in `changes/` (Liquibase formatted SQL,
`--changeset <author>:<id>`) and include it in the master changelog. **Never edit a changeset that has already run
anywhere**: Liquibase stores checksums and refuses to start when a shipped changeset changes.

## Main tables

| Table | Holds |
|-------|-------|
| `users` | Dashboard accounts: bcrypt hash, role, enabled, must-change-password, token version |
| `runners` | Runner name, key prefix, SHA-256 of the key, last seen, version, hostname |
| `environments` | Code, Loki selector, daily collection time, maximum window |
| `investigation_jobs`, `job_events` | Jobs with status, window, lease, attempt, collection stats, redaction counts, error; event timeline |
| `incidents` | One row per fingerprint and environment: title, level, severity, status, category, first/last seen, total count |
| `incident_job_stats`, `incident_occurrences` | Per-job counts; up to five redacted occurrences per group per job |
| `incident_status_history` | Triage history (who, when, from, to, why) |
| `investigation_findings`, `suggested_fixes` | AI findings per job and incident, with root cause, confidence, payload and fixes |
| `noise_rules` | Suppress or re-rate matching incidents |
| `audit_logs` | Every change by a person or runner |

## Environments

The baseline creates one environment, `UAT`, reading `{container_name="/demo-shop-backend"}`. Point it at your own
log stream with SQL (there is no admin screen for it yet):

```sql
update environments set loki_selector = '{container_name="/my-service"}' where code = 'UAT';
insert into environments (code, display_name, loki_selector) values ('DEV', 'Development', '{app="my-service-dev"}');
```

## Noise rules

```sql
-- Suppress an incident type entirely
insert into noise_rules (exception_type, action, reason)
values ('ClientAbortException', 'SUPPRESS', 'Browser closed the connection');
-- Keep it, but at LOW severity
insert into noise_rules (message_regex, action, severity, reason)
values ('Cache key not found', 'SET_SEVERITY', 'LOW', 'Expected after cache expiry');
```

## Demo data

[`samples/demo-data/seed.mjs`](../samples/demo-data/seed.mjs) loads the synthetic dataset through the API (not with
SQL), so it always matches the current schema and business rules. See [samples/README.md](../samples/README.md).

To start over locally, drop and recreate the database (or `drop schema public cascade; create schema public;` as its
owner) and restart the backend.
