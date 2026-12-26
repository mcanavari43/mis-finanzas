# Mis Finanzas

A personal expense tracker. Accounts are created by invitation only (multi-user, admin-managed), the UI is in Spanish and Italian, and it installs as a PWA. Receipts can be scanned with the user's **own** AI key (Gemini or OpenRouter), saved encrypted in the app's settings; there are no global provider keys.

**All rights reserved.** The code is published for display only: no license is granted to use, copy, modify or distribute it.

## Run it locally

Requires JDK 22. Docker is **not** required.

```bash
cp .env.example .env     # then fill in the values (see the comments inside)
./mvnw spring-boot:run   # http://localhost:8080
```

| Goal | Command |
|---|---|
| Normal run (H2 file in `./data/expenses`) | `./mvnw spring-boot:run` |
| Production profile (PostgreSQL) | only through `deploy/prod/compose.yml`, see [deploy/README.md](deploy/README.md) |

The app aborts at startup unless `APP_MASTER_KEY`, `APP_PUBLIC_BASE_URL` and (on an empty database) `APP_ADMIN_EMAIL` / `APP_ADMIN_PASSWORD` are set. A `.env` file in the working directory is read automatically (real environment variables win). Plain http on a LAN address needs `SESSION_COOKIE_SECURE=false`.

Optional: the "forgot password" email is sent only when `MAIL_HOST` (SMTP server), `MAIL_FROM` (sender address) and usually `MAIL_PORT` (587), `MAIL_USERNAME` and `MAIL_PASSWORD` are set; without `MAIL_HOST` nothing is sent. See [deploy/README.md](deploy/README.md), section 13.14.

The public demo was removed in #110. It is preserved in the git tag `archive/demo-final` (`git checkout archive/demo-final`, then follow the `deploy/README.md` of that tag to bring it back).

## Architecture

Spring Boot 3.5, Thymeleaf, Flyway migrations. PostgreSQL in production, H2 locally and in tests.

Base package `com.misfinanzas.expensetracker`:

| Package | Responsibility |
|---|---|
| `domain` | Entities and value types |
| `repository` | Spring Data repositories |
| `service` | Business logic |
| `web` | MVC controllers |
| `admin` | Hidden admin area: users, invitations, contact requests |
| `security` | Login, throttling, password policy, secret encryption |
| `extraction` | Receipt scanning: Gemini and OpenAI-compatible (OpenRouter) extractors, model fallback and retries |
| `mail` | Outgoing email adapters (SMTP, and a no-op when mail is not configured) behind the `EmailSender` port |
| `config` | Spring configuration, startup guards, owner bootstrap |
| `backup`, `migration` | H2 backup job; importer used by the H2 to PostgreSQL migration |

Security notes:

- Strict Content-Security-Policy, sent by the app itself (no CDN; Chart.js is vendored).
- CSRF tokens on every form, including the public contact form.
- The admin area answers an ordinary 404 to anyone who is not an admin, anonymous visitors included.
- Users' AI keys are encrypted with `APP_MASTER_KEY`; losing it loses those keys, not the financial data.
- Per-IP login throttle; session cookies are `Secure`, `HttpOnly`, `SameSite=Lax`.

## Tests

| Kind | Command | Notes |
|---|---|---|
| Unit | `./mvnw test` | Fast, in-memory H2, no Docker |
| Integration | `./mvnw verify` | Adds the `*IT` classes (failsafe). The PostgreSQL ITs use Testcontainers and **skip themselves without Docker**; they run in CI |
| End-to-end | `cd e2e && npm ci && npx playwright test tests/<suite>` | Playwright, in `e2e/`. Runs against a deployed instance: `E2E_BASE_URL` plus `E2E_EMAIL` / `E2E_PASSWORD` (admin) and `E2E_USER_EMAIL` / `E2E_USER_PASSWORD` (normal user) for `tests/staging`. The main Pipeline runs it against staging |

## CI/CD

Details live in [deploy/README.md](deploy/README.md) (section 12 and 15).

| Workflow | Trigger | What it does |
|---|---|---|
| `ci.yml` | Every pull request, except docs-only changes | `./mvnw verify` (including PostgreSQL ITs) in one job; the deploy-script, nginx and compose checks run in that job only when `deploy/`, `ops/` or `ci.yml` change. The merge gate |
| `pipeline.yml` | Push to `main`, except docs-only changes | One test job (`./mvnw verify`) and the script tests, then one image build; deploys staging and runs E2E. |
| `deploy-prod.yml` | Manual | Deploys an image tag to prod, but first requires a green Pipeline run for that tag's commit on `main` (`allow_unverified` is the emergency bypass) |
| `ai-review.yml` | Pull request | Advisory AI review only |

## Docs

| File | What it is |
|---|---|
| [deploy/README.md](deploy/README.md) | VPS runbook: interim instance, production cutover, staging, CI/CD, secrets |
| [docs/machete-operaciones.md](docs/machete-operaciones.md) | One-page operations cheat sheet (in Spanish) |
| [docs/runbook-h2-to-postgres.md](docs/runbook-h2-to-postgres.md) | Moving the interim H2 data into the multi-user PostgreSQL stack |
| [ops/gdpr/](ops/gdpr) | Scripts to export and delete one user's data (privacy requests) |
| [ops/migration/](ops/migration) | Scripts for the H2 to PostgreSQL data migration |
| [deploy/prod/.env.example](deploy/prod/.env.example), [deploy/staging/.env.example](deploy/staging/.env.example) | Templates for the server environment files |
| [deploy/vps/](deploy/vps), [deploy/nginx/](deploy/nginx) | Deploy, backup and smoke-check scripts; nginx configuration |

## Contributing

- Small, focused PRs. Conventional commits (`feat:`, `fix:`, `docs:`, ...).
- A PR that changes how personal data is handled must update the privacy page (`templates/privacy.html`).
- A migration needs a production database backup before it is deployed.
- Spanish UI copy uses voseo; existing copy is still being migrated (see #108).
