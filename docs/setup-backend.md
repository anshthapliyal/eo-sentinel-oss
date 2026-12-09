# Backend setup

Spring Boot 4.1 on Java 21, built with the Gradle wrapper. Source in `backend/`, packages by feature under
`com.eo.sentinel` (`auth`, `job`, `incident`, `finding`, `runner`, `common`, `config`). Data access is plain SQL
through `JdbcClient`; the schema is managed by Liquibase.

## Run

```bash
cd backend
export DB_PASSWORD=eo_sentinel            # plus the other variables you need, see configuration.md
./gradlew bootRun                         # http://localhost:8080
```

| URL | What |
|-----|------|
| `/actuator/health` | Health (`UP`/`DOWN`), no details |
| `/actuator/info` | Build info |
| `/api/**` | REST API ([api.md](api.md)) |
| `/` | The dashboard, when the image was built with it (see Docker below) |

To run against a hosted Neon database from a git-ignored `.env.local` that contains `DATABASE_URL_UNPOOLED`
(as written by `neon env pull`), use `backend/dev/bootrun-neon.ps1` (PowerShell).

## Test

```bash
./gradlew test       # unit + integration tests against a real PostgreSQL (never H2)
./gradlew build      # compile, test and package: what CI runs
```

Tests use the `test` profile (`src/test/resources/application-test.yml`) and the database
`jdbc:postgresql://localhost:5432/eo_sentinel_test` as `eo_sentinel`/`eo_sentinel` unless `TEST_DB_URL`,
`TEST_DB_USERNAME` and `TEST_DB_PASSWORD` are set. CI starts a `postgres:17` service with those values.

## Configuration

All configuration comes from environment variables (see [configuration.md](configuration.md#backend) and
[`.env.example`](../.env.example)). Nothing secret is stored in the repository. Defaults are in
`src/main/resources/application.yml`.

## Package

```bash
./gradlew bootJar                         # build/libs/*-SNAPSHOT.jar (API only, no dashboard)
```

The production image bundles the dashboard into the jar's static resources:

```bash
docker build -f deployment/Dockerfile -t eo-sentinel .      # from the repository root
docker run --rm -p 8080:8080 \
  -e DB_URL=jdbc:postgresql://host.docker.internal:5432/eo_sentinel -e DB_USERNAME=eo_sentinel \
  -e DB_PASSWORD=eo_sentinel -e JWT_SECRET=<32+ random characters> eo-sentinel
```

The image runs as a non-root user and reads `PORT` (default 8080).

## Conventions

- Schema changes: add a numbered Liquibase file under `src/main/resources/db/changelog/changes/` and include it in
  `db.changelog-master.yaml`. Never edit a changeset that has shipped ([database.md](database.md)).
- Errors: throw `ApiException` with a stable UPPER_SNAKE code; `ApiExceptionHandler` turns it into an RFC 9457
  problem response.
- Every write by a person or runner is recorded with `AuditLog`.
- Write endpoints for people need `@PreAuthorize("hasRole('ADMIN')")`; `VIEWER` is read-only.
- `src/main/resources/schemas/investigation-result-v1.json` is the AI result contract; the runner keeps a copy in
  `runner/src/test/resources/`. Change both together.
