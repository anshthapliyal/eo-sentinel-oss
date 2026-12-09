# Frontend setup

Angular 21 single-page app with standalone components, signals and reactive forms, Angular Material 3 and
Tailwind CSS 4. Source in `frontend/`.

## Run

```bash
cd frontend
npm ci
npx ng serve          # http://localhost:4200
```

The dev server proxies `/api` and `/actuator` to `http://localhost:8080` (`proxy.conf.json`), so start the backend
first. The frontend has no environment variables or secrets of its own; it always calls the API on its own origin.

## Test and build

```bash
npx ng test --watch=false                    # Vitest + jsdom
npx ng build --configuration production      # dist/sentinel-frontend/browser
```

In production the build output is copied into the backend's static resources by `deployment/Dockerfile`, so the
backend serves the dashboard and the API from one origin.

## Screens

| Route | Screen | Role |
|-------|--------|------|
| `/login`, `/forgot-password`, `/reset-password`, `/change-password` | Sign-in and password flows | everyone |
| `/dashboard` (`/` redirects here) | Dashboard: backend health, recent investigations, open incidents | ADMIN, VIEWER |
| `/investigate` | Start an investigation for an environment and time window | ADMIN |
| `/jobs`, `/jobs/:id` | Investigation list; job progress and events | ADMIN, VIEWER |
| `/incidents`, `/incidents/:id` | Incident list with filters; detail with occurrences, AI findings, history, triage | ADMIN, VIEWER (triage: ADMIN) |
| `/runners` | Create and revoke runner keys | ADMIN |
| `/users` | Create read-only or admin users, reset passwords, disable | ADMIN |

## Conventions

- One folder per screen (`dashboard`, `incidents`, `jobs`, `runners`, `users`, `auth`), shared pieces in `shared/`,
  API and auth in `core/`. All HTTP calls go through `core/api.service.ts`; response shapes are in `core/models.ts`.
- Colours come from the CSS tokens in `src/styles.scss` (light and dark via `light-dark()`); change the token values
  there to re-brand.
- Screen tests live in `src/app/screens.spec.ts`.
