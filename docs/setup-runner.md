# Runner setup

The runner (`runner/`) is a Java 21 command-line app (Spring Boot without a web server, picocli). It runs on a
machine that can reach your Grafana/Loki, polls the backend for work over outbound HTTPS, and runs Claude Code
locally. Command reference and behaviour details: [runner/README.md](../runner/README.md).

## Requirements

- Java 21 and Git.
- Network access to Grafana (often over a VPN) and to the EO Sentinel backend.
- A Grafana **service-account token with the Viewer role** that can query the Loki data source.
- Optional, for source context: local clones of the monitored application (read-only; the runner only runs
  `git fetch`, `rev-parse`, `ls-tree` and `show`).
- Optional, for AI analysis: the Claude Code CLI, installed and signed in (`claude`, then `/login`).

## Build

```bash
cd runner
./gradlew build          # compile + tests
./gradlew bootJar        # build/libs/eo-runner.jar
```

Run a command with `java -jar build/libs/eo-runner.jar <command>` (or `./gradlew bootRun --args="<command>"`).
The runner reads its configuration from the folder it is started in, so start it from `runner/` (or set
`EO_SENTINEL_HOME`).

## Configure

1. On the dashboard, **Runners**, create a runner key. It is shown once.
2. Copy the examples and fill them in (both copies are git-ignored):

   ```bash
   cp config/runner.example.yml config/runner.yml
   cp config/runner-secrets.example.properties config/runner-secrets.properties
   ```

   `config/runner.yml`: backend URL, Grafana URL and Loki data-source uid, the monitored application's root Java
   package, and the clones to read. `config/runner-secrets.properties`: the runner key and the Grafana token.
   Every property is listed in [configuration.md](configuration.md#runner).
3. Check everything: `java -jar build/libs/eo-runner.jar status` (backend, runner key, Grafana, source clones;
   exit code 0 when all pass).

The environment's Loki selector (which log stream to read) is stored in the backend's `environments` table; the
baseline migration creates `UAT` with `{container_name="/demo-shop-backend"}`. Change it for your application
(see [database.md](database.md#environments)).

## Commands

| Command | Use |
|---------|-----|
| `status` | Health check of every dependency |
| `daemon [--once]` | Poll for jobs; collect, submit evidence and (by default) analyse each one |
| `daily [--environment UAT]` | One-shot daily investigation for schedulers: wake the backend, run today's job, retry, exit |
| `analyze <jobId>...` / `analyze --all-ready` | Run Claude Code headless on collected jobs and submit the results |
| `submit <jobId>` | Submit an `investigation-result.json` written in an interactive Claude Code session in the job's workspace |

Workspaces are written to `runner/workspaces/<jobId>/` and logs of scheduled runs to `runner/logs/` (both
git-ignored).

## Try it with the fake Loki

No Grafana yet? [`samples/fake-loki`](../samples/fake-loki) generates synthetic "demo shop" logs for any time
window: ordinary request traces plus null-pointer errors, payment timeouts, duplicate-key errors, SMS failures with
phone numbers and IPs (to show redaction), expired JWTs (suppressed by a noise rule) and recurring warnings.

```bash
node samples/fake-loki/server.mjs                       # http://localhost:3100
```

`runner/config/runner.yml`:

```yaml
runner:
  backend:
    base-url: http://localhost:8080
  grafana:
    base-url: http://localhost:3100
    datasource-uid: loki
  source:
    app-package: com.example.shop
  daemon:
    auto-analyse: false        # set to true once Claude Code is installed and signed in
```

`runner/config/runner-secrets.properties`:

```properties
runner.backend.api-key=<the key from the Runners page>
runner.grafana.token=any-value-for-the-fake-loki
```

Then, from `runner/`:

```bash
java -jar build/libs/eo-runner.jar status        # "Source" fails without a clone: expected, source context is optional
# On the dashboard: Investigate, environment UAT, a window within the last few hours.
java -jar build/libs/eo-runner.jar daemon --once
```

The job moves to **Ready for review** with the grouped, redacted incidents. With Claude Code signed in, run
`java -jar build/libs/eo-runner.jar analyze --all-ready` (or turn `auto-analyse` on) to get AI findings.

## Daily schedule (Windows)

`scripts/register-daily-task.ps1` registers a Windows scheduled task that runs `scripts/daily.cmd`
(`java -jar build\libs\eo-runner.jar daily`) every day at 10:00 while you are logged on; pass `-At 08:30` for
another time. Rebuild with `gradlew bootJar` after changing the code. On Linux or macOS, run
`java -jar build/libs/eo-runner.jar daily` from cron or a systemd timer in the `runner/` folder.

## What leaves the machine

Only redacted, size-capped excerpts and selected source files, sent to the EO Sentinel backend and to the AI
provider behind Claude Code. The Grafana token and Git credentials stay on the runner machine. Make sure your
organisation allows sending these excerpts and source files to that provider before enabling analysis.
