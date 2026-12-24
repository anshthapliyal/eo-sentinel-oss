# EO Sentinel runner

Java 21 command-line app (Spring Boot + picocli) that runs on a machine that can reach Grafana/Loki (often a
Windows laptop on a VPN). It reads the monitored application's logs from Grafana/Loki and source from local
clones of its repos, redacts and groups the evidence, writes an investigation workspace, runs Claude Code on
it, and talks to the EO Sentinel backend (`../backend`) over outbound HTTPS only. The README
describes every command and the setup; read it before changing behaviour.

## Commands

```
./gradlew build                          # compile + tests (what CI runs)
./gradlew test
./gradlew bootJar                        # builds build/libs/eo-runner.jar, used by the scheduled task
./gradlew bootRun --args="status"        # or daily / daemon --once / analyze <jobId> / submit <jobId>
```

Gradle's daemon cannot start inside some sandboxes: run Gradle from a normal terminal. After changing code
that the daily task uses, rebuild with `bootJar`, or the task keeps running the old jar.

## Layout (`src/main/java/com/eo/sentinel/runner/`)

| Package | What |
|---------|------|
| `cli` | picocli commands: `status`, `daily`, `daemon`, `analyze`, `submit` |
| `job` | `Daemon` (polling, daily attempts and retries), `JobProcessor` (collect pipeline), `AnalysisService` / `Analyser`, `BackendWaker`, `HeartbeatKeeper` |
| `client` | `BackendClient` (runner API, `Authorization: Runner <key>`), `BackendHealthClient`, `LokiClient` |
| `parse` | Log line stitching and parsing (`LogParser`, `StackAnalyzer`, `Normaliser`) |
| `sanitise` | `Redactor`: masks emails, IPs, JWTs, auth headers, secrets, phone/ID numbers, user/session ids |
| `group` | `EventGrouper`: groups events into incidents by fingerprint |
| `source` | Read-only Git access to the application clones (`fetch`, `rev-parse`, `ls-tree`, `show` only) |
| `workspace` | Writes the per-job workspace Claude reads |
| `analysis` | `ProcessClaudeInvoker` (headless `claude`, tools Read/Grep/Glob only), result schema validation |

## Configuration

- Defaults: `src/main/resources/application.yml`.
- Local, git-ignored: `config/runner.yml` and `config/runner-secrets.properties` (copies of the
  `*.example.*` files), read from the folder the runner starts in or from `EO_SENTINEL_HOME`.
- Keep all runner configuration in this folder. Do not use `C:\eo-sentinel\config`.
- Never print, copy or commit the values in `config/runner-secrets.properties` (runner API key, Grafana
  token).
- `workspaces/`, `logs/` and `repositories/` are working data and are git-ignored.

## Daily schedule

`scripts/register-daily-task.ps1` registers the Windows task "EO Sentinel daily investigation", which runs
`scripts/daily.cmd` (`java -jar build\libs\eo-runner.jar daily`) at 10:00 with a 5 h limit. Retries happen
inside the run (`runner.daily` in `application.yml`), because Task Scheduler does not retry a non-zero exit.
`daily` first waits for the backend to answer `/actuator/health` (it may be asleep or restarting). Output goes to
`logs/daily.log`. Ask the user before registering or changing the scheduled task.

## Rules

- Only sanitised, size-capped excerpts and source files may leave the machine. Raw logs are never stored or
  sent; anything new that is sent or written to a workspace must go through `Redactor`.
- The application clones are read-only: never check out, reset or write to them.
- The Claude run gets read-only tools (no shell, edits or web). Keep it that way.
- `src/test/resources/investigation-result-v1.json` is a copy of the backend's
  `backend/src/main/resources/schemas/investigation-result-v1.json`; change both together.
- Windows quirks already handled, keep them: the invoker quotes each argument itself
  (`ProcessClaudeInvoker.windowsQuote`), and drops `$schema` / `$id` from the schema passed to Claude Code.
