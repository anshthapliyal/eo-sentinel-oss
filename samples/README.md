# Samples and demo data

Everything in this folder is **synthetic**. It describes a fictional "demo shop" Spring Boot service
(`com.example.shop`). Names, e-mail addresses (`example.com`), phone numbers, IP addresses (the `203.0.113.0/24`
documentation range), ids and messages are made up. Use it to try EO Sentinel without access to real logs.

| Path | What |
|------|------|
| [`demo-data/dataset.json`](demo-data/dataset.json) | Demo incidents (7 groups), AI investigation reports (5 findings), jobs and triage changes |
| [`demo-data/seed.mjs`](demo-data/seed.mjs) | Loads the dataset into a running backend through the API |
| [`fake-loki/server.mjs`](fake-loki/server.mjs) | A stand-in for Grafana + Loki that generates logs for any time window |
| [`fake-loki/demo-shop.log`](fake-loki/demo-shop.log) | The log scenarios fake-loki repeats (errors, warnings, stack traces, personal data to redact) |
| [`api/`](api) | Request and response examples captured from a backend loaded with this data, plus error responses |

All scripts need Node.js 18+ and nothing else.

## Demo dashboard data

1. Start the backend and dashboard ([getting started](../docs/getting-started.md)) and sign in once as the
   bootstrap admin to set a new password.
2. Run:

   ```bash
   EO_URL=http://localhost:8080 EO_EMAIL=admin@example.com EO_PASSWORD='<your password>' \
     node samples/demo-data/seed.mjs
   ```

   PowerShell:

   ```powershell
   $env:EO_URL = 'http://localhost:8080'; $env:EO_EMAIL = 'admin@example.com'; $env:EO_PASSWORD = '<your password>'
   node samples/demo-data/seed.mjs
   ```

The seeder creates a runner key, then four investigations over the last three days: two **completed** with AI
findings, one **ready for review**, one **failed** (Grafana unreachable). It then acknowledges one incident and
resolves another so the triage history is filled in. Run it on a local or demo backend only. Each run adds another
set of jobs; incidents with the same fingerprint are merged, as they would be with real data.

## Fake Loki

```bash
node samples/fake-loki/server.mjs        # PORT=3200 to change the port (default 3100)
```

Point the runner at it (`runner.grafana.base-url: http://localhost:3100`, any token, any data-source uid) and start
an investigation from the dashboard. Setup: [docs/setup-runner.md](../docs/setup-runner.md#try-it-with-the-fake-loki).
To add scenarios, append a block to `demo-shop.log`; the header of the file explains the format.

## API examples

| File | Shows |
|------|-------|
| `auth-login.json` | Sign-in request and response |
| `environments.json`, `jobs-list.json`, `job-detail.json` | Investigations as the dashboard reads them |
| `incidents-list.json`, `incident-detail.json` | Incidents, occurrences, AI findings and status history |
| `runner-occurrences-request.json` | What a runner submits after collecting a window |
| `investigation-result.json` | An AI investigation result that satisfies the result schema |
| `errors.json` | Error responses: bad credentials, validation, window rules, invalid state, invalid result, bad runner key |

Tokens and keys in the captures are replaced with placeholders.
