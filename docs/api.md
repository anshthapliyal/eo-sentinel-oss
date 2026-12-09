# API

Base path `/api`, JSON in and out, timestamps in ISO-8601 UTC. Example payloads captured from a backend loaded with
the synthetic demo data are in [`samples/api/`](../samples/api).

## Authentication

| Caller | Header | How to get it |
|--------|--------|---------------|
| People (dashboard) | `Authorization: Bearer <jwt>` | `POST /api/auth/login`; valid 8 hours; revoked by logout, password change, reset or disable |
| Runners | `Authorization: Runner <key>` | Created by an ADMIN with `POST /api/runners`; shown once; only `/api/runner/**` accepts it |

Roles: `ADMIN` can do everything; `VIEWER` can only read. A user with `mustChangePassword: true` can only call
`/api/auth/me`, `/api/auth/change-password` and `/api/auth/logout` until the password is changed.

## Endpoints

### Auth (`/api/auth`)

| Method | Path | Auth | Body → Response |
|--------|------|------|-----------------|
| POST | `/login` | none | `{email, password}` → `{token, expiresAt, user}`; 401 `BAD_CREDENTIALS`, 429 `TOO_MANY_ATTEMPTS` |
| GET | `/me` | JWT | → `{id, email, role, mustChangePassword}` |
| POST | `/change-password` | JWT | `{currentPassword, newPassword}` (12+ characters) → new `{token, expiresAt, user}` |
| POST | `/logout` | JWT | → 200, ends every session of the user |
| POST | `/forgot-password` | none | `{email}` → 202 always (no account enumeration) |
| POST | `/reset-password` | none | `{token, newPassword}` → 204 |

### Investigations (`/api/jobs`, `/api/environments`)

| Method | Path | Role | Body → Response |
|--------|------|------|-----------------|
| GET | `/environments` | any | → `[{code, displayName, enabled, maxWindowHours, lastCollectedUntil}]` |
| GET | `/jobs?environment=UAT&limit=25` | any | → `[JobView]`, newest first |
| GET | `/jobs/{id}` | any | → `{job: JobView, events: [{id, stage, message, at}]}` |
| POST | `/jobs` | ADMIN | `{environment, windowStart, windowEnd}` → 201 `JobView` (`PENDING`). The window must end in the past and be at most `maxWindowHours` long. |
| POST | `/jobs/{id}/cancel` | ADMIN | → `JobView`; only `PENDING` or `READY_FOR_REVIEW` jobs |

### Incidents (`/api/incidents`)

| Method | Path | Role | Body → Response |
|--------|------|------|-----------------|
| GET | `/incidents?environment=&status=&severity=&jobId=&q=&page=0&size=25` | any | → `{items: [IncidentSummary], total, page, size}`, most severe and most recent first |
| GET | `/incidents/{id}` | any | → `{incident, occurrences, history, findings, jobs}` |
| PATCH | `/incidents/{id}/status` | ADMIN | `{status, reason}`; status `OPEN`, `ACKNOWLEDGED`, `RESOLVED` or `IGNORED` (reason required) |

### Administration

| Method | Path | Role | Body → Response |
|--------|------|------|-----------------|
| GET | `/runners` | ADMIN | → `[{id, name, keyPrefix, revokedAt, lastSeenAt, version, hostname, createdAt}]` |
| POST | `/runners` | ADMIN | `{name}` (letters, digits, `.`, `-`, `_`) → 201 `{runner, apiKey}`; the key is shown only here |
| POST | `/runners/{id}/revoke` | ADMIN | → runner |
| GET | `/users` | ADMIN | → `[{id, email, role, enabled, mustChangePassword, ...}]` |
| POST | `/users` | ADMIN | `{email, role, mustChangePassword}` → 201 `{user, password}`; the generated password is shown only here |
| POST | `/users/{id}/disable`, `/users/{id}/enable` | ADMIN | → user; signs a disabled user out |
| POST | `/users/{id}/reset-password` | ADMIN | `{mustChangePassword}` → `{user, password}` |

### Runner API (`/api/runner`, runner key)

| Method | Path | Body → Response |
|--------|------|-----------------|
| POST | `/hello` | `{version, hostname}` → `{runnerId, workAvailable}` |
| GET | `/jobs/next` | → 200 `{id, environment, lokiSelector, type, windowStart, windowEnd, status, attempt}` (claims it, 5-minute lease) or 204 |
| POST | `/jobs/daily` | `{environment}` → today's `DAILY` job: 201 created, 200 existing |
| GET | `/jobs?status=READY_FOR_REVIEW` | → assignments in that status |
| GET | `/jobs/{id}` | → `JobView` |
| POST | `/jobs/{id}/heartbeat` | `{stage, message}` → `JobView`; renews the lease (`COLLECTING` moves a claimed job on) |
| POST | `/jobs/{id}/occurrences` | **Idempotency-Key** required. Grouped, redacted evidence ([example](../samples/api/runner-occurrences-request.json)) → `{jobStatus, activeIncidents, incidents: [{incidentId, fingerprint, status, severity, isNew}]}` |
| POST | `/jobs/{id}/analysis/start` | → `JobView` (`ANALYSING`) |
| POST | `/jobs/{id}/complete` | **Idempotency-Key** required. Investigation result ([schema](../backend/src/main/resources/schemas/investigation-result-v1.json), [example](../samples/api/investigation-result.json)) → `{status: "COMPLETED", findings}` |
| POST | `/jobs/{id}/fail` | **Idempotency-Key** required. `{code, message}` → `JobView` (retried, back to review, or `FAILED`) |
| GET | `/schema/investigation-result/1` | → the JSON Schema |

### Operations

`GET /actuator/health` (public, no details) and `GET /actuator/info`.

## Errors

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem documents with a stable `code`:

```json
{
  "type": "urn:eo-sentinel:WINDOW_TOO_LARGE",
  "title": "Bad Request",
  "status": 400,
  "detail": "The window cannot exceed 168 hours",
  "instance": "/api/jobs",
  "code": "WINDOW_TOO_LARGE"
}
```

Validation failures use `code: "VALIDATION_FAILED"` and list the fields in `errors`. More examples, captured from a
running backend: [`samples/api/errors.json`](../samples/api/errors.json).

| Status | Typical codes |
|--------|---------------|
| 400 | `VALIDATION_FAILED`, `BAD_WINDOW`, `WINDOW_TOO_LARGE`, `ENVIRONMENT_DISABLED`, `BAD_STATUS`, `REASON_REQUIRED`, `CURRENT_PASSWORD_INCORRECT`, `PASSWORD_UNCHANGED`, `INVALID_RESET_LINK`, `IDEMPOTENCY_KEY_REQUIRED` |
| 401 | `BAD_CREDENTIALS` on sign-in; an empty 401 for a missing, expired or revoked token or runner key |
| 403 | role not allowed, or password change required |
| 404 | `NOT_FOUND` |
| 409 | `INVALID_STATE`, `NOT_JOB_OWNER`, `EMAIL_TAKEN`, `RUNNER_NAME_TAKEN`, `IDEMPOTENCY_KEY_REUSED` |
| 422 | `INVALID_RESULT` (an investigation result that fails validation; `errors` lists why) |
| 429 | `TOO_MANY_ATTEMPTS` |

## Sample requests

```bash
API=http://localhost:8080/api

# Sign in
TOKEN=$(curl -s -X POST $API/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"admin@example.com","password":"<password>"}' | jq -r .token)

# Start an investigation for the last 6 hours
END=$(date -u -d '-5 min' +%FT%TZ); START=$(date -u -d '-6 hours' +%FT%TZ)
curl -s -X POST $API/jobs -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"environment\":\"UAT\",\"windowStart\":\"$START\",\"windowEnd\":\"$END\"}"

# Open HIGH incidents
curl -s "$API/incidents?status=OPEN&severity=HIGH" -H "Authorization: Bearer $TOKEN"

# Acknowledge one
curl -s -X PATCH $API/incidents/<id>/status -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"status":"ACKNOWLEDGED","reason":"Looking into it"}'

# As a runner: claim the next job
curl -s $API/runner/jobs/next -H "Authorization: Runner <runner key>"
```
