# Deploying the public demo

> **The public demo is OFF since 2026-10-16.** The Pipeline jobs "Deploy dev
> (demo)" and "E2E dev" are skipped unless the repository variable
> `DEMO_ENABLED` is `'true'`, and the container is stopped on the VPS. Full
> removal of the demo (and of this runbook) is tracked in #110. Everything
> below describes the demo as it was; use it only to turn it back on.

Runbook for **https://demo.finanzas.omnigestion.app**, the public demo with
fictitious data that resets every night. The interim personal instance on
https://finanzas.omnigestion.app is in section 13, and the multi-user
production stack that replaces it (PostgreSQL, the app's own login, the data
migration and the rollback) is in section 14. Staging
(https://staging.finanzas.omnigestion.app, a pre-production copy of that stack
with test data) is in section 15.

Day-to-day operations cheat sheet (in Spanish): [`docs/machete-operaciones.md`](../docs/machete-operaciones.md).

## What you get

(While the demo is off, none of this is running.)

| Piece | Where |
|---|---|
| Container `mis-finanzas-demo` (profile `demo`, in-memory H2, no API keys) | `deploy/demo/compose.yml` |
| Published port | `127.0.0.1:9200` (loopback only) |
| Port of the production instance (sections 13 and 14) | `127.0.0.1:9201`, do not use it for anything else |
| Port of staging (section 15) | `127.0.0.1:9204`, do not use it for anything else |
| nginx server block | `deploy/nginx/demo.finanzas.omnigestion.app.conf` |
| nginx rate-limit zone (http context) | `deploy/nginx/finanzas-demo-ratelimit.conf` |

How the demo behaves:

- Receipt scanning is always off in the demo. Uploads go to manual entry.
- A banner on every page says the data is fictitious and that **nothing
  entered is kept**.
- Every night at 04:00 Europe/Madrid, and on every container restart, the
  data is wiped and a fresh year ending today is seeded.
- The image ships with Chart.js vendored, so pages need nothing from a CDN.
  That is why a strict, self-only Content-Security-Policy works.

Things on the server that must **not** change:

- The existing vhost `finanzas.omnigestion.app` (proxying to
  `localhost:8095`) and its certificate. It is reserved for the real
  instance.
- Any other site in `/etc/nginx`. Never overwrite existing files, and
  always run `sudo nginx -t` before reloading.

Assumed: Ubuntu 24.04 with Docker 29 and Compose v5. nginx and certbot (with
the nginx plugin) are installed on the host. The commands run as a sudo-capable
user. `$USER` below is that user.

**Day-to-day deploys are automated** (see [CI/CD](#12-cicd)): every merge to
`main` builds an image once and pushes it to GHCR; it is deployed to the demo
only while `DEMO_ENABLED` is `'true'` (currently not).
Steps 1-8 below are the one-time server setup; steps 5, 9 and 10 also work as
a manual fallback that builds from source under the local-only tag `local`.

Every command below uses `DEPLOY_BRANCH`:

```bash
export DEPLOY_BRANCH=main
```

Set it again in every new shell session, or add the line to `~/.bashrc`.

---

## 1. Pre-flight checks

```bash
docker --version && docker compose version
nginx -v
certbot --version
# Port 9200 (demo) must be free; 9201 belongs to the personal instance (section 13).
sudo ss -ltnp | grep -E ':(9200|9201)\b' || echo "9200/9201 free"
# conf.d must be included in the http block (true on stock Ubuntu nginx).
grep -n 'conf.d/\*.conf' /etc/nginx/nginx.conf
```

## 2. Add 2 GB of swap (the server has none)

```bash
swapon --show                      # expect no output; if a swap file already exists, skip this step
sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
echo 'vm.swappiness=10' | sudo tee /etc/sysctl.d/99-swappiness.conf
sudo sysctl --system >/dev/null
free -h
```

## 3. DNS

A wildcard record already points `*.finanzas.omnigestion.app` to
`169.58.188.239`. Check it:

```bash
dig +short A demo.finanzas.omnigestion.app      # expect 169.58.188.239
dig +short AAAA demo.finanzas.omnigestion.app   # expect empty, or this server's IPv6
```

If an AAAA record exists and points somewhere else, fix or remove it before
running certbot. Otherwise the HTTP-01 challenge can fail over IPv6.

## 4. Clone the private repository with a read-only deploy key

The key is generated **on the VPS**, and only its public half goes to GitHub.
Never paste a password or personal access token anywhere.

```bash
# 4.1 Generate a dedicated key without a passphrase (used only for git pull).
ssh-keygen -t ed25519 -f ~/.ssh/mis-finanzas-deploy -N "" -C "mis-finanzas demo deploy key (read-only)"
cat ~/.ssh/mis-finanzas-deploy.pub
```

On GitHub, open **mcanavari43/mis-finanzas → Settings → Deploy keys → Add
deploy key**. Paste the `.pub` line and title it `VPS demo (read-only)`. Leave
**"Allow write access" UNCHECKED**.

```bash
# 4.2 Use that key only for this repository through a host alias.
cat >> ~/.ssh/config <<'EOF'

Host github-mis-finanzas
    HostName github.com
    User git
    IdentityFile ~/.ssh/mis-finanzas-deploy
    IdentitiesOnly yes
EOF
chmod 600 ~/.ssh/config

# 4.3 First connection: compare the fingerprint shown with GitHub's published
# ED25519 fingerprint before answering "yes":
# https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/githubs-ssh-key-fingerprints
# (SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU at the time of writing)
ssh -T git@github-mis-finanzas      # expect: "Hi mcanavari43/mis-finanzas! You've successfully authenticated..."

# 4.4 Clone the deployed branch (pushed to GitHub beforehand, see the prerequisite above).
sudo mkdir -p /opt/mis-finanzas
sudo chown "$USER": /opt/mis-finanzas
git clone -b "$DEPLOY_BRANCH" git@github-mis-finanzas:mcanavari43/mis-finanzas.git /opt/mis-finanzas
cd /opt/mis-finanzas
git log --oneline -1
```

## 5. Build and start the container

```bash
cd /opt/mis-finanzas
# Manual build from source. With CI/CD in place, deploy.sh pulls the image instead.
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --build
# The first build downloads Maven and dependencies (a few minutes).
docker compose -f deploy/demo/compose.yml ps       # wait for "healthy"
curl -fsS http://127.0.0.1:9200/actuator/health; echo   # {"status":"UP"}
curl -fsS http://127.0.0.1:9200/dashboard | grep -c 'demo-banner'   # 1
```

## 6. Install the nginx site (without touching other sites)

**Check for an older demo site first.** If an earlier set of instructions had
you create `/etc/nginx/sites-available/demo-finanzas` with the same
`server_name`, disable it now. `-` sorts before `.`, so nginx would silently
pick that file and skip the repo's CSP and rate limit.

```bash
ls -l /etc/nginx/sites-enabled/
sudo grep -rl 'server_name demo.finanzas.omnigestion.app' /etc/nginx/sites-enabled/ /etc/nginx/conf.d/ || echo "no existing demo site"
# If demo-finanzas shows up: disable it, but keep the file in sites-available as a backup.
sudo rm -f /etc/nginx/sites-enabled/demo-finanzas
```

The older `/etc/nginx/conf.d/finanzas-ratelimit.conf` (zone `finanzas`), if
you created it, can stay or be removed. It does not collide with the
`finanzas_demo` zone used here.

Now install the site. The guards **stop** if a file with the same name
already exists, so nothing is overwritten:

```bash
cd /opt/mis-finanzas
(
  set -e
  test ! -e /etc/nginx/conf.d/finanzas-demo-ratelimit.conf \
    || { echo "ABORT: /etc/nginx/conf.d/finanzas-demo-ratelimit.conf exists; compare it by hand"; exit 1; }
  test ! -e /etc/nginx/sites-available/demo.finanzas.omnigestion.app \
    || { echo "ABORT: sites-available/demo.finanzas.omnigestion.app exists; compare it by hand"; exit 1; }
  test ! -e /etc/nginx/sites-enabled/demo.finanzas.omnigestion.app \
    || { echo "ABORT: sites-enabled/demo.finanzas.omnigestion.app exists; compare it by hand"; exit 1; }
  sudo cp deploy/nginx/finanzas-demo-ratelimit.conf /etc/nginx/conf.d/finanzas-demo-ratelimit.conf
  sudo cp deploy/nginx/demo.finanzas.omnigestion.app.conf /etc/nginx/sites-available/demo.finanzas.omnigestion.app
  sudo ln -s /etc/nginx/sites-available/demo.finanzas.omnigestion.app /etc/nginx/sites-enabled/demo.finanzas.omnigestion.app
  sudo nginx -t
  sudo systemctl reload nginx
)

# Exactly ONE server block may claim the demo name (before certbot).
sudo nginx -T 2>/dev/null | grep -c 'server_name demo.finanzas.omnigestion.app'   # expect 1
curl -fsSI http://demo.finanzas.omnigestion.app/dashboard | head -n 1             # HTTP/1.1 200
```

If `nginx -t` fails, the subshell stops before the reload. Remove the
symlink (`sudo rm /etc/nginx/sites-enabled/demo.finanzas.omnigestion.app`),
run `sudo nginx -t` again and investigate.

## 7. TLS with Let's Encrypt

```bash
sudo certbot --nginx -d demo.finanzas.omnigestion.app --redirect
# certbot edits only this site's file: it adds the 443 listener and the
# certificate to the server block, plus a separate HTTP->HTTPS redirect block.
sudo nginx -t
sudo certbot renew --dry-run

# After certbot there are two server blocks for the demo name: the HTTPS one
# and the port-80 redirect.
sudo nginx -T 2>/dev/null | grep -c 'server_name demo.finanzas.omnigestion.app'   # expect 2
```

There is **no HSTS step** after certbot: the app sends HSTS itself
(`max-age=31536000`, no `includeSubDomains`, no `preload`) on every request
nginx forwards with `X-Forwarded-Proto: https`. Do **NOT** add a
`Strict-Transport-Security` `add_header` to the vhost: browsers would then get
the header twice.

## 8. Verify

The app is the single owner of `Strict-Transport-Security`,
`X-Content-Type-Options`, `X-Frame-Options`, `Content-Security-Policy` and
`Referrer-Policy`; nginx adds only `Permissions-Policy`.

```bash
# Each security header must appear exactly once: every line must end in 1.
for h in strict-transport-security x-content-type-options x-frame-options content-security-policy referrer-policy permissions-policy; do
  printf '%s: ' "$h"; curl -sI https://demo.finanzas.omnigestion.app/dashboard | grep -ci "^$h:"
done
curl -sI https://demo.finanzas.omnigestion.app/dashboard | grep -iE '^(strict-transport|referrer-policy|content-security)'
# Expect: strict-transport-security: max-age=31536000   (no includeSubDomains, no preload)
#         referrer-policy: same-origin
#         content-security-policy: default-src 'self'; script-src 'self'; ... frame-ancestors 'none'
curl -fsSI http://demo.finanzas.omnigestion.app/ | head -n 3            # 301 to https
curl -fsS https://demo.finanzas.omnigestion.app/actuator/health; echo   # {"status":"UP"}
curl -fsSI https://finanzas.omnigestion.app/ | head -n 1                # existing site still answers as before
```

Then on a phone, open https://demo.finanzas.omnigestion.app:

- The banner is visible.
- Add an expense: saving works, which proves the CSRF token and the forwarded
  headers work behind the proxy.
- The dashboard chart renders.

Logs, including the nightly `Demo data reset: ...` line:

```bash
docker compose -f /opt/mis-finanzas/deploy/demo/compose.yml logs -f --tail=100
```

### 8.1 Apply the single-owner headers to the running demo

Older copies of the demo vhost added the five headers in nginx as well, so the
live demo sent each one twice. Remove them **after** an app image with the
single-owner headers is deployed (otherwise the old image's weaker CSP is all
that is left).

Do **not** copy the repo file over the live vhost: certbot edited the live file
(the `listen 443 ssl` listener, the `ssl_certificate*` lines, the
`options-ssl-nginx.conf` include and the HTTP->HTTPS redirect block), and the
repo file only holds the plain-HTTP block, so a copy would drop TLS. Delete
only the five `add_header` lines instead:

```bash
V=/etc/nginx/sites-available/demo.finanzas.omnigestion.app
H='^[[:space:]]*add_header[[:space:]]+(Strict-Transport-Security|X-Content-Type-Options|X-Frame-Options|Content-Security-Policy|Referrer-Policy)[[:space:]]'
B=/root/demo.finanzas.vhost.pre-single-owner.bak
sudo test -e "$B" || sudo cp -a "$V" "$B"                        # the rollback copy; a re-run keeps the original
sudo grep -nE "$H" "$V"                                          # the lines that will go
sudo sed -i -E "/$H/d" "$V"
sudo grep -cE "$H" "$V"                                          # expect 0
sudo grep -c 'listen 443 ssl' "$V"                               # certbot's listener is still there (expect 1 or more)
sudo nginx -t && sudo systemctl reload nginx
```

Then check that each header appears exactly once (every line must end in 1):

```bash
for h in strict-transport-security x-content-type-options x-frame-options content-security-policy referrer-policy permissions-policy; do
  printf '%s: ' "$h"; curl -sI https://demo.finanzas.omnigestion.app/dashboard | grep -ci "^$h:"
done
```

If `nginx -t` fails, nothing was reloaded: restore the copy and test again
(`sudo cp -a "$B" "$V" && sudo nginx -t`).

nginx-generated responses (429 from `limit_req`, 413, 502/504 while the app is
down) now carry only `Permissions-Policy`; they are static bodies without user
data, so this is accepted.
The personal instance gets the same change in 14.3.

## 9. Update (manual fallback)

With CI/CD this happens on every merge to `main`. By hand, from source:

```bash
cd /opt/mis-finanzas
IMG=ghcr.io/mcanavari43/mis-finanzas
docker tag "$IMG:local" "$IMG:local-previous"             # keep the running image for rollback
git tag -f demo-previous                                  # remember the deployed commit
git fetch && git checkout "$DEPLOY_BRANCH" && git pull --ff-only
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --build
docker compose -f deploy/demo/compose.yml ps               # wait for "healthy"
```

A restart reseeds the demo, which is expected.

## 10. Roll back

With CI/CD, `deploy.sh` rolls back on its own when the health check fails.
To go back to an earlier CI image by hand (images already on the server need
no registry login; see `docker images ghcr.io/mcanavari43/mis-finanzas`):

```bash
cd /opt/mis-finanzas
IMAGE_TAG=sha-<previous> docker compose -f deploy/demo/compose.yml up -d --no-build --pull never
```

Note that the next merge to `main` deploys again. To pin a version, revert the
bad commit on `main` instead.

After a manual build (step 9), back to the previous image:

```bash
cd /opt/mis-finanzas
IMG=ghcr.io/mcanavari43/mis-finanzas
docker tag "$IMG:local-previous" "$IMG:local"
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --no-build
```

Or rebuild an earlier commit (or tag) of the deployed branch:

```bash
cd /opt/mis-finanzas
git log --oneline -10 "$DEPLOY_BRANCH"
git checkout --detach demo-previous      # or: git checkout --detach <good-commit-of-$DEPLOY_BRANCH>
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --build
# The next update (step 9) checks out "$DEPLOY_BRANCH" again before pulling.
```

If a change to the nginx site is the problem, restore the file from the repo
(or from certbot's edited copy), then run `sudo nginx -t && sudo systemctl reload nginx`.

## 11. Remove the demo completely

```bash
cd /opt/mis-finanzas
docker compose -f deploy/demo/compose.yml down
sudo rm /etc/nginx/sites-enabled/demo.finanzas.omnigestion.app
sudo nginx -t && sudo systemctl reload nginx
sudo certbot delete --cert-name demo.finanzas.omnigestion.app
# Optional: sudo rm /etc/nginx/sites-available/demo.finanzas.omnigestion.app /etc/nginx/conf.d/finanzas-demo-ratelimit.conf
#           (then: sudo nginx -t && sudo systemctl reload nginx)
```

## 12. CI/CD

### How it flows

```
PR (any base) ──► CI: ./mvnw -B verify + deploy-script tests   (the merge gate)
              └─► AI review: advisory comments, never blocks
push to main ──► Pipeline (one chained graph):

  Unit tests ─────────┐                ┌─► Deploy dev (demo) ─► E2E dev ─────┐
  PostgreSQL ITs ─────┼─► Build image ─┤                                     ├─► Deploy prod
  Deploy script tests ┘                └─► Deploy staging ─► E2E staging ────┘   (skipped unless enabled)
                                           (skipped unless STAGING_ENABLED)

manual fallback ──► "Deploy prod" workflow, pick a sha-<shortsha> tag ──► 127.0.0.1:9201
```

| Workflow | File | Trigger |
|---|---|---|
| CI | `.github/workflows/ci.yml` | Every pull request |
| AI review | `.github/workflows/ai-review.yml` | PR opened / synchronize / ready for review (not drafts) |
| Pipeline | `.github/workflows/pipeline.yml` | Push to `main` of `mcanavari43/mis-finanzas` |
| Deploy prod | `.github/workflows/deploy-prod.yml` | Manual (`workflow_dispatch`) only; refuses a tag whose Pipeline run on `main` is not `success` (12.9) |

Pipeline jobs:

| Job | Needs | What it does |
|---|---|---|
| Unit tests | — | `./mvnw -B test` (surefire) |
| PostgreSQL ITs | — | failsafe `*IT` classes only (Testcontainers PostgreSQL) |
| Deploy script tests | — | shellcheck + `deploy/vps/test-deploy.sh` |
| Build image | the three test jobs | Builds this push's commit once, pushes `ghcr.io/mcanavari43/mis-finanzas:sha-<shortsha>` and `:main`. The only job with `packages: write` |
| Deploy dev (demo) | Build image | Environment `dev`; SSH `deploy dev sha-<shortsha>`. Concurrency group `deploy-dev`: never overlaps another dev deploy |
| E2E dev | Deploy dev | Playwright (`e2e/tests/demo`), matrix `desktop-chromium` + `iphone-webkit`, against https://demo.finanzas.omnigestion.app after `/actuator/health` is UP and `/` redirects to `/dashboard`. Writes one `E2E <run id>` expense (the demo resets nightly). HTML report uploaded on failure |
| Deploy staging | Build image | **Skipped unless the repository variable `STAGING_ENABLED` is `true`** (15.7). Environment `staging`; SSH `deploy staging sha-<shortsha>`, health on 127.0.0.1:9204, rollback to the previous staging tag on failure. Concurrency group `deploy-staging` |
| E2E staging | Deploy staging | Playwright (`e2e/tests/staging`), same matrix, against https://staging.finanzas.omnigestion.app after health is UP and `/` redirects to `/login`. Signs in with `E2E_EMAIL` / `E2E_PASSWORD`; covers the dashboard chart, an expense added and deleted, settings, an invitation used by a new account (disabled afterwards), the lockout message and the security headers. List reporter only, no report upload (nothing produced with the credentials leaves the runner) |
| Deploy prod | E2E dev (and E2E staging once `STAGING_ENABLED` is `true`) | Environment `prod`; SSH `deploy prod sha-<shortsha>` with the SAME tag dev tested. **Skipped unless the repository variable `PROD_PIPELINE_ENABLED` is `true`** (12.7). Concurrency group `deploy-prod`, shared with `deploy-prod.yml`. The last node: no browser E2E for prod (its credentials never go into CI). The check is `deploy.sh` itself, which waits for `/actuator/health` on 127.0.0.1:9201 and, if it never turns UP, rolls back to the previous prod tag and exits non-zero, failing the job |

Run the E2E checks locally (Node 20+). The target host picks the suite
(`tests/demo` for the demo, `tests/staging` for anything else; `E2E_SUITE`
overrides it):

```bash
cd e2e
npm ci
npx playwright install chromium webkit
E2E_BASE_URL=https://demo.finanzas.omnigestion.app npx playwright test tests/demo
# Staging: the E2E account from Bitwarden, typed at the prompt so it stays out of the history.
read -r -p 'E2E email: ' E2E_EMAIL; read -r -s -p 'E2E password: ' E2E_PASSWORD; echo
E2E_EMAIL="$E2E_EMAIL" E2E_PASSWORD="$E2E_PASSWORD" \
  E2E_BASE_URL=https://staging.finanzas.omnigestion.app npx playwright test tests/staging
```

On the VPS, GitHub Actions can do exactly one thing: run
`/opt/mis-finanzas-deploy/deploy.sh` as the user `finanzas-deploy`, which
accepts only `deploy <dev|staging|prod> sha-<hex>`. The job's `GITHUB_TOKEN` (valid
only while the job runs) is sent over stdin so the VPS can log in to GHCR,
pull, and log out. No long-lived token is stored on the VPS. Prod is refused
until `deploy/prod/compose.yml` exists.

Run the steps below once, in order. Commands marked **PC** run on your
computer (Git Bash, with `gh` logged in). Everything else runs on the VPS as
your sudo user.

### 12.1 Switch the VPS checkout to `main`

The checkout only provides the compose file now; images come from GHCR.

```bash
cd /opt/mis-finanzas
git fetch origin
git checkout main
git pull --ff-only
git log --oneline -1
```

Deploys do **not** run `git pull`. When a merge changes
`deploy/demo/compose.yml` or `deploy/vps/deploy.sh`, pull here by hand (and
reinstall the script, step 12.3).

### 12.2 Create the deploy user

```bash
sudo useradd --create-home --shell /bin/bash finanzas-deploy
sudo passwd -l finanzas-deploy                 # no password: key login only
sudo usermod -aG docker finanzas-deploy
sudo install -d -o finanzas-deploy -g finanzas-deploy -m 750 \
  /var/lib/mis-finanzas-deploy /var/log/mis-finanzas-deploy
command -v curl flock                          # both must exist (stock Ubuntu has them)
```

**Membership in the `docker` group is root-equivalent.** Whoever gets a shell
as `finanzas-deploy` owns the server. What limits the GitHub key is the forced
command in `authorized_keys` (step 12.4), so never add a second key for this
user without the `restrict,command=` prefix.

If `/etc/ssh/sshd_config` (or a file in `sshd_config.d/`) has `AllowUsers` or
`AllowGroups`, add `finanzas-deploy` there and reload sshd.

### 12.3 Install the deploy script (root-owned)

```bash
sudo install -d -o root -g root -m 755 /opt/mis-finanzas-deploy
sudo install -o root -g root -m 755 /opt/mis-finanzas/deploy/vps/deploy.sh /opt/mis-finanzas-deploy/deploy.sh
ls -l /opt/mis-finanzas-deploy/deploy.sh       # -rwxr-xr-x root root
```

The deploy user can run it but not change it. It is copied, not symlinked,
so a change on `main` only takes effect after you review it and run the
`install` line again.

### 12.4 SSH key pair for GitHub Actions

Generate it on your PC **or** on the VPS. The private key goes **only** into
the GitHub secret. Never paste it into a chat, an issue or a file in the repo.

**PC** (in an empty, private folder):

```bash
ssh-keygen -t ed25519 -f ./finanzas-actions -N "" -C "github-actions deploy (mis-finanzas)"
scp ./finanzas-actions.pub <you>@<VPS_HOST>:/tmp/finanzas-actions.pub
gh secret set VPS_DEPLOY_SSH_KEY -R mcanavari43/mis-finanzas < ./finanzas-actions
```

VPS, bind the public key to the forced command:

```bash
# Root owns the home dir, ~/.ssh and authorized_keys, so the docker-group
# deploy user can never rewrite or replace its own key restrictions.
sudo chown root:root /home/finanzas-deploy
sudo chmod 755 /home/finanzas-deploy
sudo install -d -o root -g root -m 755 /home/finanzas-deploy/.ssh
printf 'restrict,command="/opt/mis-finanzas-deploy/deploy.sh" %s\n' \
  "$(cat /tmp/finanzas-actions.pub)" | sudo tee /home/finanzas-deploy/.ssh/authorized_keys >/dev/null
sudo chown root:root /home/finanzas-deploy/.ssh/authorized_keys
sudo chmod 644 /home/finanzas-deploy/.ssh/authorized_keys
rm /tmp/finanzas-actions.pub
```

`restrict` turns off every forwarding, the PTY and `~/.ssh/rc` (including
options added to OpenSSH later), and `command=` replaces whatever the client
asks to run with `deploy.sh`. Nothing writes to the home directory: Docker
credentials live in a per-run temp dir.

If you generated the pair on the VPS instead, run `gh secret set
VPS_DEPLOY_SSH_KEY < key` wherever `gh` and the key are, never by pasting.

Keep the local private key only until the checks in 12.8 pass, then delete
it (`rm -f ./finanzas-actions`): the secret becomes the only copy.

### 12.5 Pin the VPS host key

**PC**. Use the same host name or IP you will store in `VPS_HOST`:

```bash
ssh-keyscan -t ed25519 <VPS_HOST> > vps_known_hosts
ssh-keygen -lf vps_known_hosts                 # note the SHA256:... fingerprint
```

VPS, the fingerprint must be **identical**:

```bash
ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
```

If they differ, stop: something is between you and the server. If they match:

```bash
gh secret set VPS_KNOWN_HOSTS -R mcanavari43/mis-finanzas < vps_known_hosts
gh secret set VPS_HOST -R mcanavari43/mis-finanzas --body "<VPS_HOST>"
rm vps_known_hosts
```

The workflows connect on port 22 with `StrictHostKeyChecking=yes`.

### 12.6 Token for the AI review

**PC**, with the Claude Code CLI logged in to your subscription:

```bash
claude setup-token                             # prints a long-lived OAuth token
gh secret set CLAUDE_CODE_OAUTH_TOKEN -R mcanavari43/mis-finanzas   # paste it at the prompt
```

Without this secret the AI review job is skipped, not failed. Fork and
Dependabot PRs never receive secrets, so they are skipped too. Reviews are
posted as `github-actions[bot]` (the workflow passes its own `GITHUB_TOKEN`,
so the Claude GitHub App is not needed).

### 12.7 Secrets and environments

| Secret (repository level) | Value |
|---|---|
| `VPS_HOST` | Host name or IP of the VPS |
| `VPS_DEPLOY_SSH_KEY` | Private key from 12.4 |
| `VPS_KNOWN_HOSTS` | `ssh-keyscan` line from 12.5 |
| `CLAUDE_CODE_OAUTH_TOKEN` | Token from 12.6 |
| `E2E_EMAIL` / `E2E_PASSWORD` | Staging's E2E account (15.1, 15.7). Move them into the `staging` environment once environment secrets are available |

`GITHUB_TOKEN` is provided by Actions; do not create it.

Environments `dev` and `prod`: the workflows reference them, and GitHub
creates a referenced environment that does not exist yet when the workflow
runs. On a **private** repo on the Free plan you cannot create them by hand,
and environment secrets, required reviewers and wait timers are unavailable.
That is why the secrets above are repository secrets. Once the repo is public:

1. Settings → Environments → `prod` → **Required reviewers** → add yourself.
   Manual prod deploys then wait for your approval.
2. In `prod` and `dev` → **Deployment branches and tags** → Selected
   branches → `main`.
3. Move the `VPS_*` secrets into the `prod` (and `dev`) environment and
   delete the repository copies.

**Until then, anyone with write access can effectively deploy prod.** The
`VPS_*` secrets are repository secrets, so any workflow on any branch can
read them, and the only thing stopping a prod deploy is that
`deploy/prod/compose.yml` does not exist yet. Keep write access to yourself
while the repo is private.

Check what exists with `gh api repos/mcanavari43/mis-finanzas/environments`.

| Repository variable | Value |
|---|---|
| `DEMO_ENABLED` | `true` turns on the Pipeline's "Deploy dev (demo)" and "E2E dev" jobs. Unset since 2026-10-16: the public demo is off and its container is stopped on the VPS (`docker compose -f deploy/demo/compose.yml down`). |
| `STAGING_ENABLED` | `true` turns on the Pipeline's "Deploy staging" and "E2E staging" jobs. Set it only once the VPS side of section 15 exists (15.7). |
| `PROD_PIPELINE_ENABLED` | `true` turns on the Pipeline's "Deploy prod" job. Leave it unset (or anything else) while the repo is private: without required reviewers on `prod`, every push to `main` would deploy prod with no approval. |

Set it only after step 1 above (required reviewers on `prod`), so the job
waits for your approval: Settings → Secrets and variables → Actions →
Variables, or `gh variable set` (12.9).

### 12.8 First run and checks

**PC**: the forced command must refuse anything else:

```bash
ssh -i ./finanzas-actions finanzas-deploy@<VPS_HOST> 'bash' </dev/null                      # ERROR: rejected: ...
ssh -i ./finanzas-actions finanzas-deploy@<VPS_HOST> 'deploy prod sha-0000000' </dev/null   # refusing to deploy prod ...
rm -f ./finanzas-actions
```

Then merge a PR to `main` and watch the Pipeline: tests → Build image →
Deploy dev (demo) → E2E dev. On the VPS:

```bash
sudo tail -n 50 /var/log/mis-finanzas-deploy/deploy.log
sudo cat /var/lib/mis-finanzas-deploy/dev.tag    # currently deployed tag
```

The first push creates the private package `ghcr.io/mcanavari43/mis-finanzas`,
linked to the repo. If the VPS pull is denied, open the package → Package
settings → **Manage Actions access** and give the repository Read access.

### 12.9 Deploy to prod

Prod is the personal/multi-user instance (sections 13 and 14, port 9201). The VPS
refuses prod with a clear message until its checkout contains
`deploy/prod/compose.yml`. The first deploy of the multi-user stack is the
cutover of section 14 (it needs the data migration and the PostgreSQL image on
the host first); the workflow is for the deploys after it.

**From the Pipeline** (once the repo is public and `prod` has required
reviewers): set the repository variable, then every push to `main` that
passes E2E dev waits at "Deploy prod" for your approval (**Review
deployments**):

```bash
gh variable set PROD_PIPELINE_ENABLED -R mcanavari43/mis-finanzas --body true
```

**Manually** (the fallback, and the only way while the repo is private):

Actions → **Deploy prod** → Run workflow (branch `main`) → `image_tag` =
`sha-<shortsha>` of an image the Pipeline already built, for example the one
on dev:

```bash
gh workflow run deploy-prod.yml -R mcanavari43/mis-finanzas -f image_tag=sha-abc1234
```

The workflow first resolves the tag to its commit and fails unless the
Pipeline run for that commit on `main` has finished with conclusion `success`
(so every E2E job passed or was skipped); the error names the run URL. For an
emergency rollback to a tag whose run is missing or red, add
`-f allow_unverified=true`: the gate then only logs a warning.

### 12.10 Branch protection (once the repo is public)

Not available for private repos on the Free plan. After making the repo
public: Settings → Rules → Rulesets → New branch ruleset:

- Target: the default branch (`main`). Enforcement: Active.
- **Restrict deletions**: on.
- **Block force pushes**: on.
- **Require a pull request before merging**: on.
- **Require status checks to pass**: on, with "Require branches to be up to
  date". Add the CI checks `Build and test` and `VPS deploy script`. Do
  **not** add `Claude review (advisory)`: the AI review is advisory.

### 12.11 Known limitations

- **Deploy ordering.** Dev deploys share the `deploy-dev` concurrency group
  and never cancel a running deploy; a newer pending deploy replaces an older
  pending one. GitHub still does not strictly guarantee push order, so if two
  merges land close together, the older image can be deployed last. Check
  `/var/lib/mis-finanzas-deploy/dev.tag` against the latest commit on `main`,
  and re-run the newest Pipeline run's "Deploy dev (demo)" job if they differ.
- **Prod deploys from the Pipeline stay off.** Keep `PROD_PIPELINE_ENABLED`
  unset until the `prod` environment can have required reviewers (a public
  repo or a paid plan). Without them, every push to `main` that passes E2E
  dev would deploy prod with nobody approving it.
- **E2E against a moving target.** E2E dev tests whatever the demo serves when
  it runs. If a newer run deploys in between, the older run tests the newer
  image.
- **Personal-instance backups are neither offsite nor encrypted.** The
  nightly H2 zips (13.7) sit on the VPS disk, next to the database, in
  plain form. Copying them off the box is manual for now; encrypt any copy
  that leaves the server (for example with `age` or `gpg`) and keep the key
  outside the VPS.
- **Logging.** `deploy.sh` writes to `/var/log/mis-finanzas-deploy/deploy.log`,
  which the deploy user owns and can therefore edit. Runs are not sent to
  syslog/journald, so there is no tamper-resistant audit trail yet, and the
  log has no rotation (add a logrotate rule if it grows).

## 13. Personal instance (interim)

> **Historical once section 14 is done.** The multi-user production stack
> replaces everything below that describes the interim setup (the H2 volume,
> `deploy/prod/compose.yml` of that time, nginx basic auth, fail2ban on basic
> auth, the H2 backups). Sections 13.2, 13.9, 13.10 and 13.11 stay current: they
> describe settings that the production stack still uses.

A real, single-user instance for personal use on
**https://finanzas.omnigestion.app**, until the multi-user work replaces it.
The app has no login yet, so nginx puts **HTTP basic auth** in front of it.

| Piece | Where |
|---|---|
| Container `mis-finanzas-prod` (DEFAULT profile, H2 file on a volume) | `deploy/prod/compose.yml` |
| Published port | `127.0.0.1:9201` (loopback only) |
| Data volume | `mis-finanzas-prod-data`, mounted at `/data` (`/data/expenses.mv.db`) |
| Nightly backups | `/data/backups/expenses-<yyyyMMdd-HHmm>.zip`, 03:30 Madrid, newest 14 kept |
| Instance secrets (master key, owner account) | `deploy/prod/.env` on the VPS only (gitignored) |
| nginx blocks for the existing certbot vhost | `deploy/nginx/finanzas.omnigestion.app.conf` |
| nginx rate-limit zone (http context) | `deploy/nginx/finanzas-personal-ratelimit.conf` |

The profile is the default one on purpose: not `demo`, and not `prod`, which
is reserved for the multi-user PostgreSQL profile. Deploys over CI use the
same forced command as the demo: `deploy prod sha-<shortsha>` (12.9).

Run everything on the VPS as your sudo user, after this change is merged and
pulled into `/opt/mis-finanzas` (12.1), and after reinstalling the deploy
script (12.3).

### 13.1 Basic-auth password file

Generate the password with Bitwarden's generator, **at least 16 characters**
(random, not a passphrase you reuse anywhere), and keep it there; type it
only at the `htpasswd` prompt. `-B` stores a bcrypt hash. Basic auth is the
only lock on real data until the multi-user login lands, so a short or reused
password is not acceptable here.

```bash
sudo apt-get install -y apache2-utils
sudo htpasswd -B -c /etc/nginx/.htpasswd-finanzas <user>
sudo chown root:www-data /etc/nginx/.htpasswd-finanzas
sudo chmod 640 /etc/nginx/.htpasswd-finanzas   # nginx (www-data) can read it, others cannot
```

### 13.2 Instance secrets file (.env)

Create the file empty and owned by the deploy user (compose reads it as the
user that runs `docker compose`), then fill it in an editor. Never paste the
values into a chat, an issue or a commit.

```bash
cd /opt/mis-finanzas
sudo install -m 600 -o finanzas-deploy -g finanzas-deploy /dev/null deploy/prod/.env
sudoedit deploy/prod/.env
```

Receipt-reading API keys no longer live in this file. `GEMINI_API_KEY`,
`OPENROUTER_API_KEY`, `ANTHROPIC_API_KEY` and `RECEIPT_EXTRACTOR_PROVIDER` are
**ignored** (they can be deleted): each user saves their own provider key in
the app's settings page (13.10). **After upgrading, open `/settings` and enter
your provider key**; until you do, uploads fall back to manual entry.

Pre-upgrade step for the multi-user work: this file must carry the owner
account. Add these two lines **before** deploying any image that
includes the multi-user login:

```
APP_ADMIN_EMAIL=you@example.com
APP_ADMIN_PASSWORD='...'
```

**Watch out for `$` in any value of this file, the admin password above all.**
Compose interpolates `$` inside `.env` values, even when the file is used as
`env_file`, so an unquoted `APP_ADMIN_PASSWORD=abc$Wxyz` reaches the app as
`abc` (`$Wxyz` is read as an empty variable) without any warning, and the
admin you meant to create never exists. Wrap the value in single quotes, which
compose takes literally (`APP_ADMIN_PASSWORD='abc$Wxyz'`), or generate the
password without `$` (in Bitwarden, regenerate until it has none).

The app creates that admin at startup, only while it has no accounts at all
(once any account exists the variables are ignored; on the production stack of
section 14 delete them from `.env` after the first successful boot). The
password must be 12-64 characters (at most 72 bytes), different from the
email and not a common password; generate it with Bitwarden. A malformed
email (anything but name@domain.tld, the form the login page accepts) or a
weak password stops the container with a message naming the variable (the
email is shown, the password never). If the variables are missing the container still
starts and logs a warning, but nobody can log in (the login form sits behind
nginx basic auth). Under the `prod` profile of section 14 the same situation,
an empty database without both variables, refuses to start instead. The tenant-ownership migration (V5) gives every existing
transaction, category and budget to the lowest-id **enabled** admin (a
disabled admin never becomes the owner; the startup log names the chosen
owner by email), so a database that already holds data and has no enabled
admin **will not start** without the two variables: the container exits
with a message pointing back to this section, before it changes the schema.
Set them and restart. The demo does not use them (it discards its own
fictitious rows and reseeds them for the demo user, but only when the
database holds no account other than the demo user; with a real account
present it refuses to start instead of wiping anything).

### 13.3 Start the container

Either build on the VPS from the checkout:

```bash
cd /opt/mis-finanzas
sudo -u finanzas-deploy env IMAGE_TAG=local docker compose -f deploy/prod/compose.yml up -d --build
```

or deploy an image the Pipeline already pushed (12.9):

```bash
gh workflow run deploy-prod.yml -R mcanavari43/mis-finanzas -f image_tag=sha-<shortsha>
```

Health (from the VPS, which bypasses basic auth):

```bash
curl -fsS http://127.0.0.1:9201/actuator/health                        # {"status":"UP"}
docker inspect --format '{{.State.Health.Status}}' mis-finanzas-prod   # healthy
```

### 13.4 nginx

```bash
cd /opt/mis-finanzas
sudo install -o root -g root -m 644 deploy/nginx/finanzas-personal-ratelimit.conf /etc/nginx/conf.d/
sudo cp /etc/nginx/sites-available/finanzas /root/finanzas.vhost.bak
sudoedit /etc/nginx/sites-available/finanzas
sudo nginx -t && sudo systemctl reload nginx
```

In the editor, inside the `listen 443 ssl` server block only: delete the old
`location / { proxy_pass http://localhost:8095; ... }` and paste the lines
between the BEGIN and END markers of
`deploy/nginx/finanzas.omnigestion.app.conf`. Leave every certbot line alone.
If `nginx -t` fails, restore the backup and reload.

The pasted block sends this vhost's errors, including every failed
basic-auth attempt, to `/var/log/nginx/finanzas.error.log`, and limits
`location /` to 30 requests per minute per IP (burst 20; a cold page load
needs at most 5).

**fail2ban** bans an IP after repeated wrong passwords, using the stock
`nginx-http-auth` filter on that log only. Install it if `fail2ban-client`
is missing (`sudo apt-get install -y fail2ban`), then:

```bash
sudo tee /etc/fail2ban/jail.d/finanzas-basic-auth.local >/dev/null <<'EOF'
# Interim personal instance: wrong basic-auth passwords on finanzas.omnigestion.app.
[finanzas-basic-auth]
enabled  = true
filter   = nginx-http-auth
# The stock filter (default mode) matches only unknown users and password
# mismatches, never the credential-less first request every browser makes,
# so normal visits are not counted.
port     = http,https
logpath  = /var/log/nginx/finanzas.error.log
backend  = auto
maxretry = 5
findtime = 10m
bantime  = 1h
# Repeat offenders are banned for longer each time, up to a week.
bantime.increment = true
bantime.maxtime   = 1w
EOF
sudo fail2ban-client -t                    # configuration OK
sudo systemctl restart fail2ban
sudo fail2ban-client status finanzas-basic-auth
```

Check it end to end: one wrong password from your phone (mobile data, not
your home IP), then:

```bash
sudo fail2ban-regex /var/log/nginx/finanzas.error.log nginx-http-auth   # "Failures: ... matched"
sudo fail2ban-client status finanzas-basic-auth                          # "Total failed: 1"
sudo fail2ban-client set finanzas-basic-auth unbanip <ip>                # if you lock yourself out
```

### 13.5 Verify

```bash
U=https://finanzas.omnigestion.app
curl -s -o /dev/null -w '%{http_code}\n' "$U/dashboard"                    # 401
curl -s -o /dev/null -w '%{http_code}\n' -u <user> "$U/dashboard"          # 200 (prompts for the password)
curl -s -o /dev/null -w '%{http_code}\n' "$U/manifest.webmanifest"         # 200 without credentials
curl -s -o /dev/null -w '%{http_code}\n' "$U/icons/apple-touch-icon.png"   # 200 without credentials
curl -sI "$U/dashboard" | grep -i -E 'strict-transport|content-security|x-content-type'   # each exactly once
```

### 13.6 Install on the iPhone

Safari → https://finanzas.omnigestion.app → enter the basic-auth user and
password → Share → **Add to Home Screen**. The manifest and icons are public,
so the install picks up the name and the icon.

Known behaviour: the home-screen app keeps its own session, separate from
Safari, and does not store basic-auth credentials permanently. Expect a
password prompt on first launch and again whenever iOS has evicted the app
from memory (after some time in the background, or a restart). This has not
been tested on a device. The multi-user login (with remember-me) replaces
basic auth later.

### 13.7 Backups

The app writes a consistent online backup every night (H2 `BACKUP TO`). The
zips live on the same disk as the database and are not encrypted (12.11), so
also copy them off the box and encrypt the copy, for example weekly from
your PC:

```bash
ssh <you>@<VPS_HOST> 'sudo tar -C /var/lib/docker/volumes/mis-finanzas-prod-data/_data -cf - backups' > finanzas-backups-$(date +%Y%m%d).tar
```

Restore: stop the container, unzip `expenses.mv.db` from a backup into the
volume (ownership `10001:10001`), start it again.

### 13.8 Before the multi-user upgrade

The multi-user work rewrites `V1__initial_schema.sql`, so its Flyway checksum
changes and that image refuses to start on this database: the H2 data is
**copied** into PostgreSQL instead of upgraded in place. The whole procedure
(backup, copy, import under the owner's account, verification, rollback) is
section 14 and [`docs/runbook-h2-to-postgres.md`](../docs/runbook-h2-to-postgres.md).
Do not deploy any multi-user image onto this H2 database by hand, and leave
`PROD_PIPELINE_ENABLED` unset until the cutover is done, so nothing deploys to
this instance by accident.

Also set `APP_ADMIN_EMAIL` and `APP_ADMIN_PASSWORD` in `deploy/prod/.env`
(13.2) before that first deploy: they create the owner account, and without
them the production profile refuses to start on the new, empty database.

### 13.9 Client IP and the login throttle

Login failures are throttled per email+address and per address (5 and 50 per
15 minutes). The address is `request.getRemoteAddr()`, which Tomcat's
RemoteIpValve (`server.forward-headers-strategy=native`, the default)
rewrites from `X-Forwarded-For`. That is only safe because all three hold:

- The container port is published on `127.0.0.1` only, so nothing but the
  host's nginx can connect.
- nginx **overwrites** the header: `proxy_set_header X-Forwarded-For
  $remote_addr;` (already in `deploy/nginx/finanzas.omnigestion.app.conf`;
  never `$proxy_add_x_forwarded_for`, which appends to a client-supplied value).
- Tomcat honours the header only from `server.tomcat.remoteip.internal-proxies`:
  loopback and `172.16.0.0/12` (the Docker bridge, where nginx appears from).
  Tomcat's default would also trust `10/8` and `192.168/16`.
- HSTS depends on the same rule: the app sends it only when Tomcat trusts
  nginx's `X-Forwarded-Proto: https`. If nginx ever reaches the container from
  outside these ranges (e.g. a custom Docker address pool), HSTS disappears
  silently and redirects switch to http. The smoke check (14.5) catches it, so
  run it after every deploy.

Keep `FORWARD_HEADERS_STRATEGY` unset (native) for this instance; with
`framework` every visitor would share nginx's address and the per-address cap
would lock everyone out together. Sessions, remember-me revocation and the
throttle counters live in memory: single instance only, and they reset on
restart (sessions do not survive a restart anyway).

### 13.10 Master key for the users' AI keys (APP_MASTER_KEY)

Each user stores their own receipt-reading API key (OpenRouter or Gemini) in
the app's settings page; it is the only key used to read that user's receipts
(there are no shared, global provider keys). **After upgrading from a version
that read `GEMINI_API_KEY` / `OPENROUTER_API_KEY` from this file, open
`/settings` and enter your provider key**, or uploads fall back to manual
entry. Those keys are encrypted with AES-256-GCM using a
master key that lives only in the environment. **Outside the demo profile the
app refuses to start without a valid `APP_MASTER_KEY`**, which includes this
instance (default profile): add it to `deploy/prod/.env` **before** deploying
any image that includes the AI settings, or the container exits at startup
with a message pointing back to this section.

Generate it once, on the VPS or your machine (it must be the base64 of
exactly 32 random bytes):

```bash
openssl rand -base64 32
```

Store it in two places and nowhere else:

1. `deploy/prod/.env` on the VPS (same file as 13.2, mode 600), as one line:
   `APP_MASTER_KEY=<the generated value>`. Never paste it into a chat, an
   issue or a commit.
2. Bitwarden (a secure note), so a rebuilt VPS can be given the same key.

Warning: **if the key is lost or changed, every stored AI key becomes
unrecoverable.** Each user then has to enter their key again in the settings
page (the app treats an undecryptable key as "no key", so uploads fall back to
manual entry). Financial data (transactions, categories, budgets) and the
accounts are not encrypted with this key and are unaffected. Do not rotate it
casually, and keep it out of the backups of the data volume.

The demo does not use it (it never stores a key).

### 13.11 Public address for invitation and reset links (APP_PUBLIC_BASE_URL)

The admin panel (`/admin`, visible to administrators only) creates invitation
links (`/register?token=...`) and password-reset links (`/reset?token=...`).
Those links are built from `APP_PUBLIC_BASE_URL`, **never from the request's
Host header**, so a forged `Host` or `X-Forwarded-Host` cannot make the app hand
out a link that points at another site.

Set it in `deploy/prod/.env` to the address people really use, as an absolute
URL with no trailing path, no query string and no credentials:

```
APP_PUBLIC_BASE_URL=https://finanzas.omnigestion.app
```

- **There is no default, and the value is required.** Outside the demo
  profile the app refuses to start without `APP_PUBLIC_BASE_URL` (the message
  names the variable and this section). This includes this instance (default
  profile): add the line to `deploy/prod/.env` **before** deploying any image
  that includes the admin panel, or the container exits at startup.
- It must be `https`. Plain `http` is accepted only for a loopback host
  (`localhost`, `127.x.x.x`, `[::1]`), for a local run such as
  `APP_PUBLIC_BASE_URL=http://localhost:9201` in a gitignored `.env`; and under
  the `prod` profile even a loopback address must be `https`. A name that only
  starts like localhost (`localhost.example.com`) is not loopback.
- The app also refuses to start when the value is not an absolute http(s) URL
  (credentials, a query string or a fragment are rejected too); the message
  names `app.public-base-url` and never echoes the value.
- A link is shown once, in the page that creates it: the database keeps only a
  hash, so a lost link cannot be recovered, only revoked and replaced. Send it
  over a private channel.
- Lifetimes: invitations last 48 hours (`APP_INVITATION_TTL`), reset links 24
  hours (`APP_RESET_TTL`). Both accept values such as `12h` or `48h`, and 48
  hours is the maximum: the app refuses to start if either is set higher (so an
  old `APP_INVITATION_TTL=7d` in a `.env` file must be lowered or removed).
- Each pending invitation and reset link has a Regenerate button in the admin
  panel: it revokes that link and shows a new one (once) for the same target.
- nginx access logs would record the query string of `/register?token=...` and
  `/reset?token=...` (and the `Referer` of the form post that follows). The
  production nginx files keep them out: `deploy/nginx/finanzas-logging.conf`
  defines a path-only log format and `finanzas.omnigestion.app.conf` uses it
  (section 14.3).
- A reset link is redeemed at `/reset?token=...`; the user lands on the login
  page afterwards and is not signed in automatically.

### 13.12 Landing page and the "Quiero usarla" contact form

An anonymous visitor to `/` sees a public landing page: what the app does, a
"Beta" notice, a six-step guided tour with screenshots and a link to the
sign-in page. A signed-in user going to `/` is still sent to `/dashboard`, and
the demo (which signs every visitor in) is unchanged. The page has no form and
collects nothing; it sets no cookie of its own.

Its **"Quiero usarla"** button leads to `/contacto`, a public form (production
and staging only; it does not exist in the demo) where a visitor leaves a name,
a way to be contacted, how they track spending today, what other apps got wrong
and what they would like the app to do:

- Requests are stored in the `contact_request` table (Flyway V10). They belong
  to no account and hold no IP address. The admin reads them under
  **Administration > Solicitudes**, marks them as answered and deletes them
  once they are no longer needed (the privacy notice promises that, and
  deletion on request).
- Anti-spam with no captcha or third party: a honeypot field hidden by CSS, a
  minimum fill time (`APP_CONTACT_MIN_FILL_SECONDS`, default 3: faster
  submissions, or a POST that never loaded the form, are thanked but not
  stored) and at most 5 stored requests per hour per client address, using the
  same in-memory limiter and forwarded address as the login throttle (13.9).
- The page needs a session for its CSRF token; the landing page and
  `/privacidad` still open none.
- The smoke check (14.5) asserts that `/contacto` is public in prod and staging
  and absent (404) in the demo.
- The screenshots live in `src/main/resources/static/landing/` (WebP, light and
  dark). They come from the public demo (fictitious data only) and are
  regenerated with `cd e2e && node scripts/capture-landing-screenshots.cjs`.
- Search engines: the landing page should be indexable, so the prod nginx block
  no longer adds `X-Robots-Tag: noindex, nofollow` (staging keeps it). The
  sign-in, registration, reset and admin pages carry their own
  `<meta name="robots" content="noindex, nofollow">`. If the live vhost still
  has that `add_header X-Robots-Tag` line, remove it (14.3); the smoke check
  (14.5) reports it.

### 13.13 Language and cookies

The first visit is shown in the browser's language: any Italian preference in
`Accept-Language` (`it`, `it-IT`, `it-CH`, in the browser's order and weights)
means Italian, anything else (Spanish, English, ...) means Spanish. A choice
made with the ES/IT switch is remembered across sessions in the `lang` cookie
and wins over the browser from then on.

The app sets only technical cookies, so it needs no consent banner:

| Cookie | Purpose | Lifetime |
|---|---|---|
| `JSESSIONID` | the signed-in session (HttpOnly, Secure, SameSite=Lax) | the browser session |
| `remember-me` | "keep me signed in" (HttpOnly, Secure, SameSite=Lax) | 30 days |
| `lang` | the language chosen with the ES/IT switch, `es` or `it` only (HttpOnly, SameSite=Lax, Secure over https) | 1 year |
| `tone` | the tone chosen for the monthly insights (SameSite=Lax, Secure over https) | 1 year |

## 14. Production cutover to the multi-user instance

Replaces the interim instance (section 13: one user, H2 file, nginx basic auth)
with the multi-user production stack on **https://finanzas.omnigestion.app**.
Everything below runs on the VPS, in this order; the data part has its own
runbook, [`docs/runbook-h2-to-postgres.md`](../docs/runbook-h2-to-postgres.md).

> **Never delete the old data while the rollback window is open.** During the
> whole cutover and rollback window (until 14.8) do **not** run
> `docker compose down -v`, `docker volume prune` or
> `docker system prune --volumes` (also not from a cron job or a cleanup
> habit): the old H2 volume `mis-finanzas-prod-data` is not used by the running
> stack, so `prune` would treat it as unused and delete your only way back.

| Piece | Where |
|---|---|
| Containers `mis-finanzas-prod` (app, `prod` profile) and `mis-finanzas-prod-db` (PostgreSQL 16, pinned by digest) | `deploy/prod/compose.yml` |
| Published port | `127.0.0.1:9201` (app only; PostgreSQL has no published port and sits on an internal network) |
| Database volume | `mis-finanzas-prod-pgdata` |
| Settings and secrets | `deploy/prod/.env` on the VPS only (template: `deploy/prod/.env.example`) |
| Backups | `deploy/vps/backup-postgres.sh` → `/var/backups/mis-finanzas/finanzas-<stamp>.dump`, newest 14 |
| nginx | `deploy/nginx/finanzas.omnigestion.app.conf` (block), `finanzas-personal-ratelimit.conf` and `finanzas-logging.conf` (http context) |
| Smoke check | `deploy/vps/smoke-check.sh` |
| Old interim H2 volume | `mis-finanzas-prod-data`: kept untouched as the rollback |

The ordered checklist (details in the subsections):

1. 14.1 Generate the secrets and store them in Bitwarden.
2. 14.2 **Back up the old `.env`**, then complete `deploy/prod/.env`; pull the
   PostgreSQL image and the new app image; check the old image is on the host
   and the host has memory and disk to spare.
3. Write down the old dashboard figures; stop the old app; archive the volume,
   **verify the archive and copy it off the VPS**, then copy the H2 file
   (runbook steps 2-3). **The site is down from here.**
4. 14.4 Start the new stack and import the data (runbook steps 4-7). After the
   first successful boot, **delete `APP_ADMIN_EMAIL` and `APP_ADMIN_PASSWORD`
   from `deploy/prod/.env`** and recreate the app.
5. 14.3 nginx: remove basic auth and the remember-device bits, install the new
   files, add the `access_log ... finanzas_noquery;` line to the certbot
   **port-80 block (mandatory)**, run the `nginx -T | grep -c` check (it must
   print 2), `nginx -t`, reload.
6. 14.5 Smoke check, then sign in as the owner and compare with your notes;
   enter the AI key again in `/settings`.
7. 14.6 Install the backup job, run it once, set up the monitoring (uptime
   check, dead-man's switch, freshness check, logrotate).
8. 14.8 After the rollback window: clean up the old pieces; decide on
   `PROD_PIPELINE_ENABLED`.

Rollback at any point: 14.7.

### 14.1 Secrets (Bitwarden)

Keep each of these in Bitwarden **before** they go into any file, as separate
fields of one secure note ("Mis Finanzas production"). Never paste them into a
chat, an issue, a commit or a shell history line.

| Secret | How to get it | Notes |
|---|---|---|
| `POSTGRES_PASSWORD` | `openssl rand -hex 24` | New. Only the app and the backup job use it. |
| `APP_MASTER_KEY` | already exists (13.10) | Reusing the interim value is simplest; a new one (`openssl rand -base64 32`) is also fine at the cutover, because the new database holds no stored AI keys yet (they were global environment variables, so every user enters theirs again in `/settings`). Afterwards, losing it makes every stored AI key unrecoverable. |
| `APP_ADMIN_EMAIL` / `APP_ADMIN_PASSWORD` | already exist (13.2) | Becomes the owner account (an admin) at the first start. The password must meet the policy (12-64 characters, not common, not the email). In `.env`, wrap the password in single quotes or generate it without `$`: compose interpolates `$` and silently truncates the value (13.2). Remove both from `.env` after the first successful boot (14.4). |
| `APP_PUBLIC_BASE_URL` | `https://finanzas.omnigestion.app` | Not secret, but required (13.11). |

The old basic-auth password and the remember-device secret
(`/root/.finanzas-device-secret`) are retired in 14.8; nothing in the new setup
uses them.

### 14.2 Environment file and images

**First back up the current `.env`** (it is the rollback of the settings, and
the old H2 image needs its provider keys back if you roll back):

```bash
cd /opt/mis-finanzas
sudo cp -a deploy/prod/.env /root/finanzas-env.pre-multiuser.bak
sudo chmod 600 /root/finanzas-env.pre-multiuser.bak
```

Then update `deploy/prod/.env` in place (it already carries the owner, master
key and public address from 13.2, 13.10 and 13.11): add the three `POSTGRES_*`
lines and compare with `deploy/prod/.env.example` so nothing required is
missing. **Leave the retired provider-key lines (`GEMINI_API_KEY`, ...) in
place**: the new app ignores them and a rollback to the H2 image needs them;
they are removed in 14.8. Keep mode 600.

```bash
sudoedit deploy/prod/.env
sudo -u finanzas-deploy docker compose -f deploy/prod/compose.yml config --quiet && echo "compose file OK"
sudo -u finanzas-deploy docker compose -f deploy/prod/compose.yml pull postgres   # compose runs with --pull never
sudo docker pull ghcr.io/mcanavari43/mis-finanzas:sha-<shortsha>                  # the new app image, now, not in the window
docker image inspect ghcr.io/mcanavari43/mis-finanzas:<old tag> --format '{{.Id}}' # the OLD image must still be on the host
free -m                                                                            # room for PostgreSQL (512m) next to the app (768m)
docker stats --no-stream
df -h /var/lib/docker /root /var/backups
```

If the old image is gone from the host, do not start the window: rollback would
need a rebuild from `checkpoint/main-2026-10-09` (14.7).

`config --quiet` fails with the name of any missing `POSTGRES_*` variable.
`APP_INVITATION_TTL` (default 48h) and `APP_RESET_TTL` (default 24h) are
optional; 48h is the maximum, and an old `APP_INVITATION_TTL=7d` must be
lowered or removed or the app will not start.

### 14.3 nginx: the app's login replaces basic auth

The interim instance put HTTP basic auth, and later a "remember this device"
cookie, in front of the app. Both were nginx-side only. The app has its own
login now, so **both must be removed from the VPS**; the repo's nginx block no
longer contains them. Take backups first (they are also the nginx rollback):

```bash
sudo cp -a /etc/nginx/sites-available/finanzas /root/finanzas.vhost.pre-multiuser.bak
sudo cp -a /etc/nginx/snippets/finanzas-personal.conf /root/finanzas-personal.snippet.pre-multiuser.bak 2>/dev/null || true
sudo cp -a /etc/nginx/conf.d/finanzas-device.conf /root/finanzas-device.conf.pre-multiuser.bak 2>/dev/null || true
```

1. Install the two http-context files (the rate-limit file replaces the interim
   one in place and now defines two zones; the logging file is new):

   ```bash
   cd /opt/mis-finanzas
   sudo install -o root -g root -m 644 deploy/nginx/finanzas-personal-ratelimit.conf /etc/nginx/conf.d/
   sudo install -o root -g root -m 644 deploy/nginx/finanzas-logging.conf /etc/nginx/conf.d/
   ```

2. Replace the block. Wherever the interim block lives (pasted in
   `/etc/nginx/sites-available/finanzas` as 13.4 says, or in
   `/etc/nginx/snippets/finanzas-personal.conf` if you moved it there for the
   remember-device change), delete **all** of it and paste the lines between
   BEGIN and END of `deploy/nginx/finanzas.omnigestion.app.conf`. That removes:
   `auth_basic` and `auth_basic_user_file`, the `add_header Set-Cookie
   $finanzas_set_cookie`, the `location = /remember-this-device`, and the
   `auth_basic off` manifest and icon locations. It also removes the
   `add_header` lines for `Strict-Transport-Security`,
   `X-Content-Type-Options`, `X-Frame-Options`, `Content-Security-Policy` and
   `Referrer-Policy`: the app sends those itself, and nginx keeps only
   `Permissions-Policy`. Leave every certbot line alone.

   If the multi-user block is already pasted and still has those five lines,
   delete just them with the same commands as 8.1, with
   `V=/etc/nginx/sites-available/finanzas` (or the snippet file, if the block
   lives there) and a backup named after this vhost, then `sudo nginx -t &&
   sudo systemctl reload nginx` and check with
   `deploy/vps/smoke-check.sh prod https://finanzas.omnigestion.app` (14.5).

3. **Mandatory:** in the **port-80** server block that certbot manages, add
   this line, so a plain-http request to a token link is not logged with its
   token by the default access log:

   ```
   access_log /var/log/nginx/finanzas.access.log finanzas_noquery;
   ```

   Do not skip it, and do not move on until this prints `2` (once for the 443
   block, once for the port-80 block):

   ```bash
   sudo nginx -T 2>/dev/null | grep -c 'access_log /var/log/nginx/finanzas.access.log finanzas_noquery;'
   ```

   The block no longer adds `X-Robots-Tag` either: the landing page at `/` is
   public and should be indexable (13.12). If your vhost still has
   `add_header X-Robots-Tag "noindex, nofollow" always;`, delete that line,
   then `sudo nginx -t && sudo systemctl reload nginx`.

4. Delete the remember-device map file (the new block no longer references its
   variables, and nginx fails to start if a variable disappears while the block
   still uses it, so do this after step 2):

   ```bash
   sudo rm /etc/nginx/conf.d/finanzas-device.conf
   sudo nginx -t && sudo systemctl reload nginx
   ```

   If `nginx -t` fails, restore the three backups from the commands above and
   reload; the site is back on basic auth.

Why the logging file: invitation and reset links carry their secret in the query
string (`/register?token=...`, `/reset?token=...`). The default access log
records the whole request line and the `Referer` header, which on the form post
that follows contains the same query string. `finanzas_noquery` logs only the
path and a Referer with its query cut off, and it is the only access log of the
vhost. The nginx **error** log quotes the request line, query string and token
included, when a request fails upstream (for example while the app restarts)
and when a rate limit rejects a request (`limit_req_log_level warn;` sets the
level, it cannot stop the quoting). That cannot be configured away: treat
`/var/log/nginx/finanzas.error.log` as sensitive, keep it readable by root only,
rotate it, and never paste or ship it unredacted.
Check the result after a real invitation has been used:

```bash
sudo grep -c 'token=' /var/log/nginx/finanzas.access.log    # 0
```

### 14.4 Data migration and first start

Follow [`docs/runbook-h2-to-postgres.md`](../docs/runbook-h2-to-postgres.md) steps
2 to 7: stop the old app, archive and copy the H2 file, start the new stack on
an empty PostgreSQL (the app creates V1..V8 and the owner), dry-run, import,
verify. The first start must happen with the old container stopped: both want
port 9201.

After the first successful boot (the log says `Created the first admin account`)
**delete `APP_ADMIN_EMAIL` and `APP_ADMIN_PASSWORD` from `deploy/prod/.env`**.
They are only read while the database has no accounts, so they do nothing
afterwards except leave the owner's password in a file; the app keeps starting
without them. Then recreate the app so its environment no longer holds them:

```bash
sudoedit deploy/prod/.env
sudo -u finanzas-deploy env IMAGE_TAG=sha-<shortsha> \
  docker compose -f deploy/prod/compose.yml up -d --force-recreate --no-build --pull never app
```

(Keep the password in Bitwarden; the importer's wrapper only needs
`APP_ADMIN_EMAIL`, so do this after the import, runbook step 7.)

Until the first successful start the deploy script's automatic rollback is not
meaningful (see the runbook, step 4). After it, `deploy prod sha-<shortsha>`
works as for the demo: pull, `compose up`, wait for health, roll back to the
previous tag on failure. Run the "Deploy prod" workflow once with the same sha
after the cutover so the state file records it.

### 14.5 Smoke check

From your PC or any host (read-only GET requests, no credentials):

```bash
cd /opt/mis-finanzas   # or any checkout of the repo
deploy/vps/smoke-check.sh prod https://finanzas.omnigestion.app
deploy/vps/smoke-check.sh demo https://demo.finanzas.omnigestion.app
```

It checks health, that `/login` is the app's own form (not a basic-auth
prompt), that `/` is the public landing page and carries no noindex
`X-Robots-Tag` (13.12), that an anonymous visit to `/dashboard` goes to
`/login`, that `/admin` and
internal actuator endpoints are not reachable, and, over https, that each
security header appears exactly once, HSTS carries neither `includeSubDomains`
nor `preload`, and plain http redirects. On the VPS you can also check the
container directly (`prod http://127.0.0.1:9201`; the nginx checks are skipped
there). Then sign in as the owner, compare the dashboard with the figures you
noted, and open `/settings` to enter your AI provider key again (the old global
keys are gone).

Create the first invitation from `/admin` and open it in a private window to see
the registration page. Invitations last 48 hours, reset links 24 hours.

### 14.6 Backups

PostgreSQL has no in-app backup job (the H2 one stays off). Install the script
root-owned, like the deploy script (12.3), and schedule it:

```bash
cd /opt/mis-finanzas
sudo install -o root -g root -m 755 deploy/vps/backup-postgres.sh /opt/mis-finanzas-deploy/backup-postgres.sh
echo '30 3 * * * root /opt/mis-finanzas-deploy/backup-postgres.sh >> /var/log/mis-finanzas-backup.log 2>&1' \
  | sudo tee /etc/cron.d/mis-finanzas-backup
sudo chmod 644 /etc/cron.d/mis-finanzas-backup
sudo /opt/mis-finanzas-deploy/backup-postgres.sh        # run it once now
sudo ls -l /var/backups/mis-finanzas
```

It dumps inside the database container (custom format), verifies the dump with
`pg_restore --list`, keeps the newest 14 and never prints a secret. The dumps
are **not encrypted and sit on the same disk**: copy them off the box and
encrypt the copy, as before, for example weekly from your PC:

```bash
ssh <you>@<VPS_HOST> 'sudo tar -C /var/backups/mis-finanzas -cf - .' \
  | age -r <your age public key> -o finanzas-backups-$(date +%Y%m%d).tar.age
```

Restoring is in the runbook ("Restore a PostgreSQL backup"). **Do rehearse one
restore on a scratch database once**; an untested backup is a hope.

#### Pre-deploy backup (prod deploys)

Every **prod** deploy first takes a fresh, verified backup: `deploy.sh` runs
`sudo -n /opt/mis-finanzas-deploy/backup-postgres.sh` (the same script as the cron
job) before logging in to GHCR, pulling or touching any container. If it fails, the
deploy stops (exit 8) and nothing changes; the log names the dump
(`pre-deploy backup OK: finanzas-<stamp>.dump`). Dev and staging are unchanged.

Why sudo to the existing script instead of something fancier: the dumps directory is
root-only, and the deploy user only needs to *trigger* a backup, never to read it.
The script takes no input, ignores arguments and prints nothing secret, and sudo
resets the environment, so the entry grants the deploy user exactly one fixed
action. (Members of the `docker` group are root-equivalent anyway; this keeps the
intent explicit and the sudoers surface minimal.) One-time setup on the VPS, after
installing the scripts as above:

```bash
sudo install -o root -g root -m 755 /opt/mis-finanzas/deploy/vps/deploy.sh /opt/mis-finanzas-deploy/deploy.sh
sudo install -o root -g root -m 755 /opt/mis-finanzas/deploy/vps/backup-postgres.sh /opt/mis-finanzas-deploy/backup-postgres.sh

# Never write into /etc/sudoers.d directly: validate a temp file first, then install it.
# The trailing "" means "no arguments": without it sudoers would allow any arguments.
tmp="$(mktemp)"
echo 'finanzas-deploy ALL=(root) NOPASSWD: /opt/mis-finanzas-deploy/backup-postgres.sh ""' > "$tmp"
sudo visudo -cf "$tmp" \
  && sudo install -m 440 -o root -g root "$tmp" /etc/sudoers.d/finanzas-deploy-backup   # visudo must say "parsed OK"
rm -f "$tmp"
sudo -u finanzas-deploy sudo -n /opt/mis-finanzas-deploy/backup-postgres.sh   # must work without a password
```

If the backup hangs, `deploy.sh` gives up after 900 s (the timeout wraps `sudo`, so
the sudoers entry stays "this script, no arguments"). The backup script takes a lock,
so the nightly cron job, a deploy and a notebook pull never write the same file at
once (a run waits up to 5 minutes for the other, then fails).

Do this **before** the next prod deploy: without the sudoers line the deploy
stops at the backup step.

#### Daily pull to the owner's notebook (the notebook pulls; the VPS never connects to it)

The notebook (Ubuntu, user `administrator`, hostname `srv-dell`) stays suspended,
wakes itself at 04:00 local (after the 03:30 VPS cron), pulls a fresh dump over SSH
and goes back to sleep. Dumps land in `~/backups-finanzas/finanzas-YYYYMMDD-HHMM.dump`
(mode 600, newest 14 kept). This replaces the older hand-made weekly timer.

VPS side (`deploy/vps/export-latest-backup.sh`: runs the backup unless the newest
dump is younger than 30 minutes, then streams the newest dump to stdout; logs go to
stderr. The age limit stops repeated pulls from flushing the VPS history):

```bash
sudo install -o root -g root -m 755 /opt/mis-finanzas/deploy/vps/export-latest-backup.sh /opt/mis-finanzas-deploy/export-latest-backup.sh
tmp="$(mktemp)"
echo 'administrator ALL=(root) NOPASSWD: /opt/mis-finanzas-deploy/export-latest-backup.sh ""' > "$tmp"
sudo visudo -cf "$tmp" \
  && sudo install -m 440 -o root -g root "$tmp" /etc/sudoers.d/finanzas-export-backup
rm -f "$tmp"
```

The notebook's public key (`~/.ssh/finanzas_backup.pub`, created earlier; create it
with `ssh-keygen -t ed25519 -N "" -f ~/.ssh/finanzas_backup` if missing) must be in
the VPS `administrator`'s `~/.ssh/authorized_keys`, bound to that script:

```
restrict,command="sudo -n /opt/mis-finanzas-deploy/export-latest-backup.sh" ssh-ed25519 AAAA... finanzas-backup@srv-dell
```

The notebook must already trust the VPS host key (connect once by hand:
`ssh -i ~/.ssh/finanzas_backup administrator@<VPS_HOST>` and compare the
fingerprint); the job uses `StrictHostKeyChecking=yes`.

Notebook side (as `administrator`, from a checkout of this repository):

```bash
# 1. Retire the old weekly user timer/script, if present.
systemctl --user disable --now finanzas-backup.timer 2>/dev/null || true
rm -f ~/.config/systemd/user/finanzas-backup.{service,timer}; systemctl --user daemon-reload

# 2. The dump directory must exist before the first run (the service sandbox only
#    allows writing there).
install -d -m 700 ~/backups-finanzas

# 3. Install scripts, the system-sleep hook and the units (all root-owned).
sudo install -o root -g root -m 755 deploy/notebook/finanzas-backup.sh /usr/local/bin/finanzas-backup.sh
sudo install -o root -g root -m 755 deploy/notebook/finanzas-backup-suspend.sh /usr/local/bin/finanzas-backup-suspend
sudo install -o root -g root -m 755 deploy/notebook/finanzas-backup-sleep-hook.sh /usr/lib/systemd/system-sleep/finanzas-backup
sudo install -o root -g root -m 644 deploy/notebook/finanzas-backup.service deploy/notebook/finanzas-backup.timer /etc/systemd/system/
echo 'FINANZAS_BACKUP_HOST=<VPS_HOST>' | sudo tee /etc/default/finanzas-backup >/dev/null

# 4. Enable the timer. No sudoers entry is needed on the notebook.
sudo systemctl daemon-reload
sudo systemctl enable --now finanzas-backup.timer
systemctl list-timers finanzas-backup.timer      # next run: 04:00
```

Why a **system** timer and service (running as `administrator`) instead of a user
unit: `WakeSystem=true` arms an RTC wake alarm, which needs `CAP_WAKE_ALARM`; user
managers do not have it, and a user service would also need `loginctl enable-linger`
to run with nobody logged in.

How it behaves:

- **Pull.** It waits up to 150 s for the VPS SSH port after the wake-up and pulls
  with `ssh -F /dev/null`, the dedicated key and your `~/.ssh/known_hosts`
  (strict). The file goes to a temp name (`umask 077`) and is rejected if it is empty,
  has no `PGDMP` header or `pg_restore -l` (when installed) cannot read it. Then an
  atomic rename and rotation (newest 14). It tries 3 times, 5 minutes apart, then gives
  up for the day (the unit shows as failed). Worst case is 2850 s, so
  `TimeoutStartSec=60min`.
- **Sandbox.** The service has `NoNewPrivileges`, `PrivateTmp`, `ProtectSystem=strict`,
  a read-only home and write access only to `~/backups-finanzas`; there is no sudo rule.
- **Going back to sleep.** The sleep hook stamps every resume in `/run`. After the run
  (success or give-up) `finanzas-backup-suspend` (root, via `ExecStopPost=+`) suspends
  **only if** the timer started the run (not a manual start), the run began within 5
  minutes after a resume, and every user session is inactive or is locked **and** idle
  since before that resume. If you open the lid and touch anything after the wake-up
  (even just typing the password) the machine stays awake; any check that fails or
  cannot be answered also keeps it awake. The decision is logged in the service journal.

Operations:

```bash
journalctl -u finanzas-backup.service -e         # logs of the last runs, incl. "suspend-helper: ..."
sudo systemctl start finanzas-backup.service      # force a run now (never suspends: not started by the timer)
ls -l ~/backups-finanzas
```

Keep the notebook **plugged in and suspended, not powered off** (a powered-off
machine cannot be woken by the timer; with `Persistent=true` the missed run
happens at the next boot, without suspending afterwards). Test wake-from-suspend once
on your hardware, **including with the lid closed**, which is how it will normally
sleep:

1. `sudo systemctl edit finanzas-backup.timer`, add `[Timer]`, an empty `OnCalendar=`
   line and `OnCalendar=*-*-* HH:MM:00` about 5 minutes from now, then
   `sudo systemctl restart finanzas-backup.timer`.
2. Plug in power, lock the screen, close the lid (the notebook suspends) and do not
   touch it.
3. After the slot, open the lid and read `journalctl -u finanzas-backup.service -e`:
   a new dump in `~/backups-finanzas` and `suspend-helper: suspending` mean it woke with
   the lid closed and went back to sleep. (If you opened the lid before the slot you
   should instead see `staying awake`.)
4. Remove the override: `sudo systemctl revert finanzas-backup.timer`.

Note only: if the firmware does not honour RTC wake from suspend (or not with the lid
closed), the BIOS/UEFI "Auto On Time" setting can power the machine on daily at 03:55
instead; this setup does not rely on it.

Monitoring (a backup that silently stops is the usual failure):

- **Dead-man's switch.** Create a check at a service such as healthchecks.io
  (expected every 24h, grace 2h) and give its URL to the job; the script requests
  it only after a fully successful backup, and a failing ping never fails the
  backup. In `/etc/cron.d/mis-finanzas-backup` put the variable before the command:
  `30 3 * * * root BACKUP_PING_URL=https://hc-ping.com/<uuid> /opt/mis-finanzas-deploy/backup-postgres.sh >> ...`
  (the file is world-readable: use a ping URL that is not a secret, or set the
  variable from a root-only file).
- **Uptime check** from outside the VPS on `https://finanzas.omnigestion.app/actuator/health`
  (it answers `{"status":"UP"}` without details) with an alert to you.
- **Freshness check**, weekly by hand or from a root cron job: the newest dump must
  be younger than 26 hours:
  `sudo find /var/backups/mis-finanzas -name 'finanzas-*.dump' -mmin -1560 | grep -q .`
  (exit 1 means stale).
- **logrotate** for the cron job's log, `/etc/logrotate.d/mis-finanzas-backup`:

  ```
  /var/log/mis-finanzas-backup.log {
      weekly
      rotate 8
      compress
      missingok
      notifempty
  }
  ```

### 14.7 Rollback

Pick the smallest step that fixes the problem.

> **Never delete the old data while the rollback window is open.** During the
> whole cutover and rollback window (until 14.8) do **not** run
> `docker compose down -v`, `docker volume prune` or
> `docker system prune --volumes` (also not from a cron job or a cleanup
> habit): the old H2 volume `mis-finanzas-prod-data` is not used by the running
> stack, so `prune` would treat it as unused and delete your only way back.

- **A bad new image, same schema.** Images stay on the host
  (`docker images ghcr.io/mcanavari43/mis-finanzas`). Go back to the previous
  one, which only works while it understands the current schema (every image
  from the admin-panel slice on (S6a, `checkpoint/multi-user-10-s6a`) knows V1..V8):

  ```bash
  cd /opt/mis-finanzas
  sudo -u finanzas-deploy env IMAGE_TAG=sha-<previous> \
    docker compose -f deploy/prod/compose.yml up -d --no-build --pull never
  ```

  `deploy.sh` does this by itself when a deploy fails its health check.

- **Code at an earlier checkpoint.** The tags `checkpoint/multi-user-00-s1-s2a`
  to `checkpoint/multi-user-12-s6c` mark the chain slice by slice, and
  `checkpoint/main-2026-10-09` is the interim instance. To run one, build it
  locally and return to `main` afterwards:

  ```bash
  cd /opt/mis-finanzas
  git fetch --tags origin && git checkout --detach checkpoint/multi-user-12-s6c
  sudo -u finanzas-deploy env IMAGE_TAG=local docker compose -f deploy/prod/compose.yml up -d --build
  git checkout main
  ```

  Database changes only go forward: an image older than the schema will refuse
  to start or misbehave. To go back past a migration, restore a PostgreSQL dump
  taken before it (runbook, "Restore a PostgreSQL backup").

- **Back to the interim H2 instance** (the cutover itself failed, or you must
  abandon it): follow "Rollback" in the runbook. In short: `docker compose down`
  (never `-v`) on the new stack, start the old image with the old compose file
  from `checkpoint/main-2026-10-09` against the untouched volume
  `mis-finanzas-prod-data`, and restore the settings and the nginx backups of
  14.2 and 14.3 (the old image needs its provider keys back):

  ```bash
  sudo cp -a /root/finanzas-env.pre-multiuser.bak /opt/mis-finanzas/deploy/prod/.env
  sudo chown finanzas-deploy:finanzas-deploy /opt/mis-finanzas/deploy/prod/.env && sudo chmod 600 /opt/mis-finanzas/deploy/prod/.env
  sudo cp -a /root/finanzas.vhost.pre-multiuser.bak /etc/nginx/sites-available/finanzas
  sudo cp -a /root/finanzas-personal.snippet.pre-multiuser.bak /etc/nginx/snippets/finanzas-personal.conf   # if you had one
  sudo cp -a /root/finanzas-device.conf.pre-multiuser.bak /etc/nginx/conf.d/finanzas-device.conf            # if you had one
  sudo nginx -t && sudo systemctl reload nginx
  ```

  Data entered in the new instance after the cutover is not in the old H2
  database.

### 14.8 Clean-up after the rollback window

When you no longer need the way back (suggestion: two weeks of normal use, at
least one restore rehearsed, backups verified off the box), remove what the
interim setup left behind. **Check twice before deleting data**: the volume
removal below is irreversible, and `docker compose down -v`, `docker volume prune`
and `docker system prune --volumes` stay forbidden until you decided to run it.

```bash
# nginx: the basic-auth users and the remember-device secret
sudo rm -f /etc/nginx/.htpasswd-finanzas /root/.finanzas-device-secret
# fail2ban: the jail watched basic-auth failures that can no longer happen (13.4)
sudo rm -f /etc/fail2ban/jail.d/finanzas-basic-auth.local && sudo systemctl restart fail2ban
# the old H2 volume, its archive and the nginx backups
docker volume inspect mis-finanzas-prod-data          # read the name and mountpoint, make sure it is the OLD H2 volume
docker ps -a --filter volume=mis-finanzas-prod-data     # must list nothing
docker volume rm mis-finanzas-prod-data
# the retired provider-key lines of the live .env (the old backup copy holds them too)
sudoedit /opt/mis-finanzas/deploy/prod/.env
sudo rm -f /root/finanzas-h2-precutover-*.tgz /root/finanzas-*.pre-multiuser.bak /root/finanzas.vhost.bak
```

Browsers that still hold the old `mf_device` cookie keep sending it; nginx ignores
it now and it expires on its own (90 days).

`PROD_PIPELINE_ENABLED` stays unset until you want every merge to `main` that
passes E2E dev to wait for your approval at "Deploy prod" (12.9, 12.11). The app
signs people in itself now, so the interim-instance warning no longer applies,
but the 12.11 reason (required reviewers need a public repo or a paid plan)
still does.

### 14.9 Privacy requests (GDPR)

The privacy page promises access, portability, rectification and erasure, and the
GDPR requires an answer within one month. The app has no self-service export or delete, so the owner does
it by hand with the scripts in [`ops/gdpr`](../ops/gdpr): `export-user.sh <email>
<outfile>` (one JSON document, mode 600, read-only) and `delete-user.sh <email>`
(one transaction, asks for the email again, refuses the last enabled admin). They
run psql inside `mis-finanzas-prod-db` (`FINANZAS_DB_CONTAINER` overrides it, e.g.
for staging). The step-by-step procedure, the email rectification SQL and the
request log template are in
[docs/machete-operaciones.md, "Pedidos de privacidad (RGPD)"](../docs/machete-operaciones.md#pedidos-de-privacidad-rgpd).

## 15. Staging

A pre-production copy of the multi-user stack on
**https://staging.finanzas.omnigestion.app**: the same image as prod, the `prod`
profile, PostgreSQL, the app's own login. It holds **test data only**. Every
merge to `main` deploys it and runs the browser E2E suite (`e2e/tests/staging`)
against it while signed in as a dedicated E2E account. The demo (sections 1-11)
keeps running next to it for now; it goes away in a later change.

| Piece | Where |
|---|---|
| Containers `mis-finanzas-staging` (app) and `mis-finanzas-staging-db` (PostgreSQL 16, same digest as prod) | `deploy/staging/compose.yml` (compose project `mis-finanzas-staging`) |
| Published port | `127.0.0.1:9204` (app only; PostgreSQL sits on an internal network) |
| Database volume | `mis-finanzas-staging-pgdata` |
| Settings and secrets | `deploy/staging/.env` on the VPS only (template: `deploy/staging/.env.example`) |
| Memory | 512 MB (PostgreSQL) + 768 MB (app), like prod |
| nginx | `deploy/nginx/staging.finanzas.omnigestion.app.conf` (site), `finanzas-staging-ratelimit.conf` (http context), plus prod's `finanzas-logging.conf` |
| Deploy | `deploy staging sha-<shortsha>` through the same `deploy.sh`; state in `/var/lib/mis-finanzas-deploy/staging.tag` |
| Smoke check | `deploy/vps/smoke-check.sh staging <base-url>` |
| Pipeline | "Deploy staging" and "E2E staging", skipped until the repository variable `STAGING_ENABLED` is `true` |
| Backups | none: test data only, and `backup-postgres.sh` only ever reads `mis-finanzas-prod-db` |

Differences from prod, on purpose:

- **Its own secrets.** Its own `POSTGRES_PASSWORD` and `APP_MASTER_KEY`; never
  copy a prod value.
- **The admin lines stay in `.env`.** `APP_ADMIN_EMAIL` / `APP_ADMIN_PASSWORD`
  are the E2E account. They are only read while the database has no accounts,
  so keeping them lets a wiped staging database recreate the account on its
  next start (15.8).
- **`X-Robots-Tag: noindex, nofollow`** from nginx, so search engines skip it.
- **No basic auth**: the app's login protects it, and the E2E signs in through it.

The ordered checklist (run it after this section's change is merged to `main`):

1. 15.1 Generate the secrets into Bitwarden.
2. 15.2 Update the VPS checkout and **reinstall `deploy.sh`** (the old one
   rejects `deploy staging`); check memory.
3. 15.3 Create `deploy/staging/.env` (mode 600, owner `finanzas-deploy`).
4. 15.4 Start the stack the first time by hand and record its tag.
5. 15.5 nginx site, then TLS with certbot, then the port-80 access-log line.
6. 15.6 Smoke check; sign in once as the E2E account.
7. 15.7 GitHub: the secrets `E2E_EMAIL` / `E2E_PASSWORD`, then `STAGING_ENABLED=true`.

Rollback and removal: 15.8.

### 15.1 Secrets (Bitwarden)

Create one secure note "Mis Finanzas staging" with these fields **before** they
go into any file. Generate the random ones on your PC (Git Bash) and paste them
straight into Bitwarden:

| Secret | How to get it | Notes |
|---|---|---|
| `POSTGRES_PASSWORD` | `openssl rand -hex 24` | Staging only. |
| `APP_MASTER_KEY` | `openssl rand -base64 32` | Staging only, **never prod's**. Losing it only loses AI keys saved on staging. |
| `APP_ADMIN_EMAIL` | a dedicated address, e.g. `e2e-admin@staging.finanzas.omnigestion.app` | The E2E account. The app sends no mail, so it does not need a mailbox. Not your real address. |
| `APP_ADMIN_PASSWORD` | Bitwarden generator, 24+ characters | Policy: 12-64 characters, not common, not the email. Prefer letters and digits only; if it contains `$`, it must be wrapped in single quotes in `.env`. |

The same email and password become the GitHub secrets `E2E_EMAIL` and
`E2E_PASSWORD` in 15.7.

### 15.2 Checkout, deploy script and memory

```bash
cd /opt/mis-finanzas
git fetch origin && git checkout main && git pull --ff-only
git log --oneline -1                                   # the merge that added deploy/staging/
sudo install -o root -g root -m 755 deploy/vps/deploy.sh /opt/mis-finanzas-deploy/deploy.sh
grep -c 'staging' /opt/mis-finanzas-deploy/deploy.sh   # > 0: the installed script knows staging
free -m                                                # "available" must leave room for 512m + 768m
docker stats --no-stream
```

The demo, prod and staging together stay under about 2.8 GB of limits; the VPS
has about 5.6 GB available. If `available` is below 1.5 GB, stop here.

### 15.3 Environment file

```bash
cd /opt/mis-finanzas
test ! -e deploy/staging/.env || echo "STOP: deploy/staging/.env exists already; edit it instead"
sudo install -m 600 -o finanzas-deploy -g finanzas-deploy deploy/staging/.env.example deploy/staging/.env
sudoedit deploy/staging/.env       # replace every CHANGE_ME with the Bitwarden values
sudo ls -l deploy/staging/.env     # -rw------- finanzas-deploy finanzas-deploy
sudo -u finanzas-deploy docker compose -f deploy/staging/compose.yml config --quiet && echo "compose file OK"
```

`config --quiet` names any variable that is still missing. Values with a `$`
must be wrapped in single quotes (`APP_ADMIN_PASSWORD='...'`), or compose tries
to expand them.

### 15.4 First start (by hand)

Use the image the demo already runs (it is on the host, so nothing needs a
registry login), and the pinned PostgreSQL image (compose runs with
`--pull never`):

```bash
cd /opt/mis-finanzas
TAG="$(sudo cat /var/lib/mis-finanzas-deploy/dev.tag)"; echo "$TAG"     # sha-<shortsha>
docker image inspect "ghcr.io/mcanavari43/mis-finanzas:$TAG" --format '{{.Id}}'
sudo -u finanzas-deploy docker compose -f deploy/staging/compose.yml pull postgres
sudo -u finanzas-deploy env IMAGE_TAG="$TAG" \
  docker compose -f deploy/staging/compose.yml up -d --no-build --pull never
docker compose -f deploy/staging/compose.yml ps                         # both "healthy" after ~1 minute
docker logs mis-finanzas-staging 2>&1 | grep 'Created the first admin account'
curl -fsS http://127.0.0.1:9204/actuator/health; echo                   # {"status":"UP"}
deploy/vps/smoke-check.sh staging http://127.0.0.1:9204                 # nginx checks skipped on http
# Give deploy.sh a rollback target for the first pipeline deploy:
printf '%s\n' "$TAG" | sudo -u finanzas-deploy tee /var/lib/mis-finanzas-deploy/staging.tag
```

The app creates the schema (Flyway) and the E2E account on this first start.
If it does not come up, read `docker logs mis-finanzas-staging`: a missing or
invalid value in `.env` stops it with a clear message.

### 15.5 nginx and TLS

Order: the site file first (port 80 only), then certbot, which needs that
server block and edits **only that file**: it adds the 443 listener, the
certificate and a separate port-80 redirect block, and touches no other vhost.
Do not sign in to staging before TLS is in place.

The guards stop if any of the files already exists, so nothing is overwritten.
`finanzas-logging.conf` must already be installed (14.3):

```bash
cd /opt/mis-finanzas
(
  set -e
  test -e /etc/nginx/conf.d/finanzas-logging.conf \
    || { echo "ABORT: /etc/nginx/conf.d/finanzas-logging.conf is missing (README 14.3)"; exit 1; }
  test ! -e /etc/nginx/conf.d/finanzas-staging-ratelimit.conf \
    || { echo "ABORT: conf.d/finanzas-staging-ratelimit.conf exists; compare it by hand"; exit 1; }
  test ! -e /etc/nginx/sites-available/staging.finanzas.omnigestion.app \
    || { echo "ABORT: sites-available/staging.finanzas.omnigestion.app exists; compare it by hand"; exit 1; }
  test ! -e /etc/nginx/sites-enabled/staging.finanzas.omnigestion.app \
    || { echo "ABORT: sites-enabled/staging.finanzas.omnigestion.app exists; compare it by hand"; exit 1; }
  sudo install -o root -g root -m 644 deploy/nginx/finanzas-staging-ratelimit.conf /etc/nginx/conf.d/
  sudo install -o root -g root -m 644 deploy/nginx/staging.finanzas.omnigestion.app.conf \
    /etc/nginx/sites-available/staging.finanzas.omnigestion.app
  sudo ln -s /etc/nginx/sites-available/staging.finanzas.omnigestion.app \
    /etc/nginx/sites-enabled/staging.finanzas.omnigestion.app
  sudo nginx -t
  sudo systemctl reload nginx
)

# Exactly ONE server block may claim the staging name (before certbot).
sudo nginx -T 2>/dev/null | grep -c 'server_name staging.finanzas.omnigestion.app'          # 1
curl -sS -o /dev/null -w '%{http_code}\n' http://staging.finanzas.omnigestion.app/actuator/health   # 200
```

If `nginx -t` fails, the subshell stops before the reload. Remove the symlink
(`sudo rm /etc/nginx/sites-enabled/staging.finanzas.omnigestion.app`), run
`sudo nginx -t` again and investigate.

TLS (the DNS wildcard already points the name at the VPS):

```bash
sudo cp -a /etc/nginx/sites-available/staging.finanzas.omnigestion.app /root/staging.vhost.pre-certbot.bak
sudo certbot --nginx -d staging.finanzas.omnigestion.app --redirect
sudo nginx -t
sudo certbot renew --dry-run
sudo nginx -T 2>/dev/null | grep -c 'server_name staging.finanzas.omnigestion.app'          # 2
```

**Mandatory:** add the query-free access log to the port-80 redirect block
certbot just created in `/etc/nginx/sites-available/staging.finanzas.omnigestion.app`
(the block with `return 301` / `return 404`), so a plain-http request to a
token link is not logged with its token:

```
    access_log /var/log/nginx/finanzas-staging.access.log finanzas_noquery;
```

```bash
sudoedit /etc/nginx/sites-available/staging.finanzas.omnigestion.app
sudo nginx -T 2>/dev/null | grep -c 'access_log /var/log/nginx/finanzas-staging.access.log finanzas_noquery;'   # 2
sudo nginx -t && sudo systemctl reload nginx
```

As for prod, `/var/log/nginx/finanzas-staging.error.log` can quote token links:
treat it as sensitive.

### 15.6 Smoke check

From your PC or the VPS:

```bash
deploy/vps/smoke-check.sh staging https://staging.finanzas.omnigestion.app
```

Besides prod's checks (health, the app's login form, `/` → `/login`, no
`/admin` or actuator endpoints for anonymous visitors, each security header
once, HSTS without `includeSubDomains`, http → https), it requires
`X-Robots-Tag` once and with `noindex`.

Then sign in once in a browser with the E2E account, to be sure the Bitwarden
values are the ones the app has. **Do not change that password in `/settings`**
(the E2E would fail; if you do, update `.env`, Bitwarden and the GitHub secrets
together).

### 15.7 GitHub settings

**PC**, with `gh` logged in. `gh secret set` prompts for the value, so it never
lands in the shell history:

```bash
gh secret set E2E_EMAIL    -R mcanavari43/mis-finanzas    # the APP_ADMIN_EMAIL of staging
gh secret set E2E_PASSWORD -R mcanavari43/mis-finanzas    # the APP_ADMIN_PASSWORD of staging
gh variable set STAGING_ENABLED -R mcanavari43/mis-finanzas --body true
gh secret list -R mcanavari43/mis-finanzas && gh variable list -R mcanavari43/mis-finanzas
```

Where the secrets live: the E2E job runs in the `staging` environment and reads
an environment secret first, falling back to a repository secret of the same
name. **While the repo is private on the Free plan, environment secrets are not
available** (12.7), so the commands above create repository secrets, and GitHub
creates the `staging` environment itself on the first run. Once the repo is
public (or on a paid plan), move them into the environment and delete the
repository copies; the workflow needs no change:

```bash
gh secret set E2E_EMAIL    -R mcanavari43/mis-finanzas --env staging
gh secret set E2E_PASSWORD -R mcanavari43/mis-finanzas --env staging
gh secret delete E2E_EMAIL -R mcanavari43/mis-finanzas && gh secret delete E2E_PASSWORD -R mcanavari43/mis-finanzas
```

Set `STAGING_ENABLED` **last**: from the next push to `main` the Pipeline runs
Deploy staging → E2E staging next to the demo jobs, and, if
`PROD_PIPELINE_ENABLED` is on, Deploy prod also waits for E2E staging. Check
the first run on the VPS:

```bash
sudo tail -n 30 /var/log/mis-finanzas-deploy/deploy.log     # SUCCESS: staging is healthy on sha-...
sudo cat /var/lib/mis-finanzas-deploy/staging.tag
```

What the E2E leaves behind: expenses are deleted at the end of each test;
each run adds one disabled account `e2e+<run>-<attempt>-<project>-r<retry>@example.test`
(the app has no account deletion) and a lockout entry for a throwaway address
that expires on its own. Wipe everything with the data reset in 15.8 whenever
it gets noisy.

### 15.8 Rollback, pause and removal

- **A bad image.** `deploy.sh` rolls staging back to the previous
  `staging.tag` by itself when the new one never turns healthy, and fails the
  job. By hand:

  ```bash
  cd /opt/mis-finanzas
  sudo -u finanzas-deploy env IMAGE_TAG=sha-<previous> \
    docker compose -f deploy/staging/compose.yml up -d --no-build --pull never
  printf '%s\n' sha-<previous> | sudo -u finanzas-deploy tee /var/lib/mis-finanzas-deploy/staging.tag
  ```

  Or re-run "Deploy staging" of an older Pipeline run (Actions → the run →
  Re-run jobs). As for prod, an image older than the schema refuses to start;
  on staging the simple way out is the data reset below.

- **Pause the Pipeline's staging jobs** (they are skipped, the demo and prod
  jobs keep working):

  ```bash
  gh variable set STAGING_ENABLED -R mcanavari43/mis-finanzas --body false
  ```

- **Reset staging's data** (test data only; this is the one place a volume may
  be removed on purpose, and only this one, named explicitly; never `down -v`
  or `prune`):

  ```bash
  cd /opt/mis-finanzas
  sudo -u finanzas-deploy docker compose -f deploy/staging/compose.yml down
  docker volume inspect mis-finanzas-staging-pgdata --format '{{.Name}}'   # must print the STAGING volume
  docker volume rm mis-finanzas-staging-pgdata
  sudo -u finanzas-deploy env IMAGE_TAG="$(sudo cat /var/lib/mis-finanzas-deploy/staging.tag)" \
    docker compose -f deploy/staging/compose.yml up -d --no-build --pull never
  ```

  The app recreates the schema and the E2E account from `.env`.

- **Remove staging completely**: pause the jobs (above), then

  ```bash
  cd /opt/mis-finanzas
  sudo -u finanzas-deploy docker compose -f deploy/staging/compose.yml down     # the volume stays
  sudo rm /etc/nginx/sites-enabled/staging.finanzas.omnigestion.app
  sudo nginx -t && sudo systemctl reload nginx
  # Optional, once you are sure: the volume (docker volume rm mis-finanzas-staging-pgdata),
  # the certificate (sudo certbot delete --cert-name staging.finanzas.omnigestion.app),
  # sites-available/staging.finanzas.omnigestion.app, conf.d/finanzas-staging-ratelimit.conf
  # and deploy/staging/.env.
  ```

## Notes

- **Security posture.** Several measures limit what the public instance can
  be used for:
  - The container listens only on loopback.
  - It runs as a non-root user with a read-only filesystem, dropped
    capabilities and a 768 MB memory limit.
  - It carries no API keys (the demo never stores or reads one).
  - Only `/actuator/health` is exposed, without details.
  - nginx rate-limits each client IP to 10 requests/s with a burst of 40.
- **Forwarded headers.** The demo profile trusts `X-Forwarded-*`
  (`server.forward-headers-strategy=framework`). nginx overwrites all of these
  headers, and the app port is only reachable from the host itself.
- **Changing the reset time.** Edit `DEMO_RESET_CRON` in
  `deploy/demo/compose.yml` (Spring cron: `sec min hour day month weekday`),
  then run `up -d`.
