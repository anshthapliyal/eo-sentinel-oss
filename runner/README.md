# EO Sentinel runner

Java 21 command-line application that runs on a machine that can reach your Grafana/Loki (for example a
laptop on the VPN of the network the monitored application runs in). It collects logs from Grafana/Loki and
source from local clones of the monitored application, redacts and groups the evidence, prepares an
investigation workspace for Claude Code, and talks to the EO Sentinel backend over outbound HTTPS only.

The backend and dashboard live in the parent folder (`../backend`, `../frontend`). Setup guide:
[../docs/setup-runner.md](../docs/setup-runner.md). No Grafana yet? [../samples/fake-loki](../samples/fake-loki)
serves synthetic logs so you can try the whole flow locally.

## Commands

| Command | What it does |
|---------|--------------|
| `eo-runner status` | Checks the backend, the runner key, Grafana and the source repositories (exit code 0 when all are fine) |
| `eo-runner daily [--environment UAT] [--attempts N]` | The one command for the daily schedule: wakes the backend, starts today's investigation (or continues it), collects every pending job, analyses with Claude Code, then exits; an unfinished attempt is retried an hour later (4 attempts by default). Exit code 0 when today's job is finished, 1 otherwise. Safe to run again the same day |
| `eo-runner daemon [--once]` | Polls the backend for jobs. For each one: reads Loki, stitches and parses, masks personal data, groups incidents, resolves the deployed commit, gathers source, submits the evidence and writes the workspace, then analyses it with Claude Code (see below) |
| `eo-runner analyze <jobId>...` or `--all-ready` | Runs Claude Code headless on a job's workspace with read-only tools (Read, Grep, Glob), validates the result and submits it. Only needed by hand when auto-analysis is off or gave up |
| `eo-runner submit <jobId>` | Validates and submits an `investigation-result.json` that Claude wrote in an interactive session inside the workspace |

A job moves PENDING, CLAIMED, COLLECTING, READY_FOR_REVIEW (evidence ready, waiting for analysis),
ANALYSING, COMPLETED. A runner that stops responding loses its lease after five minutes and the job
is retried.

**Auto-analysis** (`runner.daemon.auto-analyse`, on by default): the daemon runs Claude Code on each job
right after collecting it, so clicking Investigate on the dashboard is the only manual step. At start-up it
also analyses jobs this machine collected earlier that are still in READY_FOR_REVIEW. A failed analysis
(for example the `claude` CLI is signed out) goes back to READY_FOR_REVIEW with the reason on the dashboard
and is retried after `analysis-retry-minutes` (30), up to `analysis-max-attempts` (4) per daemon run.
Retries are tracked in memory, so an idle daemon still makes no database calls. Set `auto-analyse: false`
in `config/runner.yml` to collect only and run `analyze` yourself.

**Daily investigation at 10:00.** The hosted service sleeps when idle, so the schedule lives on this laptop.
`scripts\register-daily-task.ps1` registers the Windows scheduled task "EO Sentinel daily investigation",
which runs `scripts\daily.cmd` (that is, `java -jar build\libs\eo-runner.jar daily`) every day at 10:00, as
you, while you are logged on. A run the laptop missed (off or asleep) starts as soon as it is back. Each
attempt first wakes the backend: the free hosting tier sleeps when idle and takes a minute or more to start,
so `daily` polls `/actuator/health` for up to 5 minutes ("Waking the backend...") before its first call.
Retries live in the run itself, because Task Scheduler does not restart a task that exits non-zero: an
attempt that cannot reach the backend or Grafana (VPN not connected), or leaves today's job unfinished, is
tried again an hour later, up to 4 attempts in all (`runner.daily` in `application.yml`; a rejected runner
key stops at once). Every attempt is logged with its start time, and the task's time limit (5 h) covers
the longest run. Each day's window
starts where the previous daily job ended (at most three days back), so days are neither skipped nor
counted twice. Output goes to `logs\daily.log`. After changing the code, run `gradlew bootJar` so the task
uses the new jar.

## Setup on the runner machine

1. Install Java 21 and Git, connect the VPN, and make sure the `claude` CLI is installed **and signed in**
   (open a terminal, run `claude`, type `/login`). `analyze` fails with a clear message when it is not.
2. Clone the repositories of the monitored application you want source context from (the runner only ever runs
   `git fetch`, `rev-parse`, `ls-tree` and `show`; it never checks out or changes them).
3. Everything the runner needs lives in this repository's folder. Copy the two examples in `config/` and
   fill them in (the copies are git-ignored; the runner reads them from the folder it is started in,
   or from `EO_SENTINEL_HOME` if you set it):

   `config/runner.yml` (copy of `runner.example.yml`):

   ```yaml
   runner:
     backend:
       base-url: http://localhost:8080          # or https://<your-service>.onrender.com
     grafana:
       base-url: http://localhost:3000          # Grafana that proxies your Loki data source
       datasource-uid: loki
     source:
       app-package: com.example.shop            # root Java package of the monitored application
       repositories:
         backend:
           path: C:/path/to/backend             # an existing clone; the runner only reads it
           branch: main                         # the branch the environment is deployed from
       info-url: ""                             # optional /actuator/info URL with the deployed commit
   ```

   `config/runner-secrets.properties` (copy of `runner-secrets.example.properties`, never committed):

   ```
   runner.backend.api-key=eor_...        # created on the dashboard's Runners page, shown once
   runner.grafana.token=glsa_...         # a Grafana service account with the Viewer role
   ```

   Job workspaces are written to `workspaces/` in the same folder (also git-ignored).

4. Run `eo-runner status`, then `eo-runner daemon`.

## What leaves the machine

Only sanitised, size-capped excerpts and source files. Emails, IP addresses, JWTs, authorization
headers, passwords/tokens/keys, phone and ID numbers, and user/session ids are masked before anything is
written to the workspace or sent. Raw logs are never stored. The Grafana token and Git credentials
stay on this machine. The Claude run can read the workspace only: no shell, no edits, no web.

## Build and run from source

```
./gradlew build
./gradlew bootRun --args="status"
```

Defaults are in `src/main/resources/application.yml`. The backend URL can also be set with the
`EO_SENTINEL_URL` environment variable.

## Notes for development

- Gradle's background process cannot start inside some sandboxes; run it from a normal terminal.
- On Windows, Java does not escape embedded quotes in arguments for native programs, so the Claude
  invoker quotes every argument itself (`ProcessClaudeInvoker.windowsQuote`).
- Claude Code's schema validator rejects the JSON Schema 2020-12 `$schema` URL, so the invoker drops
  `$schema` and `$id` from the schema it passes in; the backend keeps the full schema.
