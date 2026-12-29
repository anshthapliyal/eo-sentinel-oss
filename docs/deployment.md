# Deployment

The backend serves the Angular dashboard, so hosting EO Sentinel means running one Java process and a PostgreSQL 16+
database. Liquibase creates and upgrades the schema at start-up. The runner is not hosted: it stays on a machine that
can reach your logs (see [setup-runner.md](setup-runner.md)).

## Values to have ready

| Variable | Value |
|----------|-------|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | Your database, as `jdbc:postgresql://<host>/<db>` plus the login |
| `JWT_SECRET` | 32 or more random characters, e.g. from `openssl rand -base64 48` |
| `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PASSWORD` | First administrator; the password (12+ characters) must be changed at first sign-in |
| `PUBLIC_URL` | The address people use to open the dashboard |

All variables, including e-mail for password resets: [configuration.md](configuration.md).

## Option 1: Docker, on any host

```bash
docker build -f deployment/Dockerfile -t eo-sentinel .
docker run -p 8080:8080 --env-file .env.local eo-sentinel
```

Set `PORT` if your host expects another port. Use `/actuator/health` as the health check, and put HTTPS in front.

## Option 2: Coditas Lab

Coditas Lab is Coditas' internal platform, so this option is for people at Coditas. [`lab.yml`](../lab.yml) describes the
build, the database and the health check, and [`deployment/lab-start.sh`](../deployment/lab-start.sh) turns the lab's
`DATABASE_URL` into the `DB_*` values.

1. Change `name` in `lab.yml`: it becomes the app's address and must be unique.
2. Create the app from your repository on the lab website.
3. Set `JWT_SECRET`, `BOOTSTRAP_ADMIN_EMAIL` and `BOOTSTRAP_ADMIN_PASSWORD` there, then deploy.

Every push to the app's branch deploys automatically.

`lab-start.sh` also works on other hosts that provide a `DATABASE_URL` in the form `postgres://user:password@host:port/db`,
once the jar is built.

## Single sign-on (optional)

By default people sign in with an email and a password. To use your organisation's login instead (Google Workspace,
Keycloak, Microsoft Entra ID, Okta or any other OpenID Connect provider):

1. Register a client with the provider, with the callback `PUBLIC_URL` + `/auth/callback`.
2. Set `OIDC_ISSUER`, `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` and `OIDC_EMAIL_DOMAIN` (for example `example.com`), and
   optionally `OIDC_PROVIDER_NAME` for the button, then restart.

Everyone with an address in that domain can then sign in and starts as a read-only viewer; existing accounts keep
their role, so set `BOOTSTRAP_ADMIN_EMAIL` to an address from the domain. Password sign-in is off while single
sign-on is on. Use a provider that only issues verified email addresses. Remove any of the first three values to go
back to passwords.

## After the first deploy

1. Open `/actuator/health`: it should return `"status":"UP"`.
2. Sign in as the bootstrap administrator and choose a new password.
3. Create a runner on the **Runners** page and give its address and key to the runner.
