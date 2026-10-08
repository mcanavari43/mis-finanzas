# Deploying the public demo

Runbook for **https://demo.finanzas.omnigestion.app**, the public demo with
fictitious data that resets every night. The future real (multi-user)
instance is a separate deployment and is **not** covered here.

## What you get

| Piece | Where |
|---|---|
| Container `mis-finanzas-demo` (profile `demo`, in-memory H2, no API keys) | `deploy/demo/compose.yml` |
| Published port | `127.0.0.1:9200` (loopback only) |
| Reserved port for the future real instance | `127.0.0.1:9201`, do not use it for anything else |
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
`main` builds an image once, pushes it to GHCR and deploys it to the demo.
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
# Port 9200 (demo) must be free; 9201 stays reserved for the real instance.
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

## 7. TLS with Let's Encrypt, then HSTS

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

HSTS only takes effect on HTTPS responses, so it ships commented out.

1. Open `/etc/nginx/sites-available/demo.finanzas.omnigestion.app`.
2. In the server block that now contains `listen 443 ssl`, uncomment the
   `Strict-Transport-Security` line.
3. Keep exactly `max-age=31536000`. Do **NOT** add `includeSubDomains` or
   `preload`: other `omnigestion.app` sites must not be forced onto HTTPS by
   this demo.

```bash
sudo nano /etc/nginx/sites-available/demo.finanzas.omnigestion.app
sudo nginx -t && sudo systemctl reload nginx
```

## 8. Verify

```bash
# Each security header must appear exactly once.
curl -sI https://demo.finanzas.omnigestion.app/dashboard | grep -icE '^strict-transport-security:'   # expect 1
curl -sI https://demo.finanzas.omnigestion.app/dashboard | grep -icE '^content-security-policy:'     # expect 1
curl -sI https://demo.finanzas.omnigestion.app/dashboard | grep -iE 'strict-transport|content-security'
# Expect max-age=31536000 with no includeSubDomains, and the self-only CSP.
curl -fsSI http://demo.finanzas.omnigestion.app/ | head -n 3            # 301 to https
curl -fsS https://demo.finanzas.omnigestion.app/actuator/health; echo   # {"status":"UP"}
curl -fsSI https://finanzas.omnigestion.app/ | head -n 1                # existing site still answers as before
```

Then on a phone, open https://demo.finanzas.omnigestion.app:

- The banner is visible.
- Add an expense: saving works, which proves the same-origin check passes
  behind the proxy.
- The dashboard chart renders.

Logs, including the nightly `Demo data reset: ...` line:

```bash
docker compose -f /opt/mis-finanzas/deploy/demo/compose.yml logs -f --tail=100
```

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

  Unit tests ─────────┐
  PostgreSQL ITs ─────┼─► Build image ─► Deploy dev (demo) ─► E2E dev ─► Deploy prod
  Deploy script tests ┘                                                  (skipped unless enabled)

manual fallback ──► "Deploy prod" workflow, pick a sha-<shortsha> tag ──► 127.0.0.1:9201
```

| Workflow | File | Trigger |
|---|---|---|
| CI | `.github/workflows/ci.yml` | Every pull request |
| AI review | `.github/workflows/ai-review.yml` | PR opened / synchronize / ready for review (not drafts) |
| Pipeline | `.github/workflows/pipeline.yml` | Push to `main` of `mcanavari43/mis-finanzas` |
| Deploy prod | `.github/workflows/deploy-prod.yml` | Manual (`workflow_dispatch`) only |

Pipeline jobs:

| Job | Needs | What it does |
|---|---|---|
| Unit tests | — | `./mvnw -B test` (surefire) |
| PostgreSQL ITs | — | failsafe `*IT` classes only (Testcontainers PostgreSQL) |
| Deploy script tests | — | shellcheck + `deploy/vps/test-deploy.sh` |
| Build image | the three test jobs | Builds this push's commit once, pushes `ghcr.io/mcanavari43/mis-finanzas:sha-<shortsha>` and `:main`. The only job with `packages: write` |
| Deploy dev (demo) | Build image | Environment `dev`; SSH `deploy dev sha-<shortsha>`. Concurrency group `deploy-dev`: never overlaps another dev deploy |
| E2E dev | Deploy dev | Playwright (`e2e/`), matrix `desktop-chromium` + `iphone-webkit`, against https://demo.finanzas.omnigestion.app after `/actuator/health` is UP and `/` redirects to `/dashboard`. Writes one `E2E <run id>` expense (the demo resets nightly). HTML report uploaded on failure |
| Deploy prod | E2E dev | Environment `prod`; SSH `deploy prod sha-<shortsha>` with the SAME tag dev tested. **Skipped unless the repository variable `PROD_PIPELINE_ENABLED` is `true`** (12.7). Concurrency group `deploy-prod`, shared with `deploy-prod.yml`. The last node: no browser E2E for prod (its credentials never go into CI). The check is `deploy.sh` itself, which waits for `/actuator/health` on 127.0.0.1:9201 and, if it never turns UP, rolls back to the previous prod tag and exits non-zero, failing the job |

Run the E2E checks locally (Node 20+):

```bash
cd e2e
npm ci
npx playwright install chromium webkit
E2E_BASE_URL=https://demo.finanzas.omnigestion.app npx playwright test tests/demo
```

On the VPS, GitHub Actions can do exactly one thing: run
`/opt/mis-finanzas-deploy/deploy.sh` as the user `finanzas-deploy`, which
accepts only `deploy <dev|prod> sha-<hex>`. The job's `GITHUB_TOKEN` (valid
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

Only after the multi-user work adds `deploy/prod/compose.yml` (port 9201).
Until then the VPS refuses with a clear message.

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
- **Logging.** `deploy.sh` writes to `/var/log/mis-finanzas-deploy/deploy.log`,
  which the deploy user owns and can therefore edit. Runs are not sent to
  syslog/journald, so there is no tamper-resistant audit trail yet, and the
  log has no rotation (add a logrotate rule if it grows).

## Notes

- **Security posture.** Several measures limit what the public instance can
  be used for:
  - The container listens only on loopback.
  - It runs as a non-root user with a read-only filesystem, dropped
    capabilities and a 768 MB memory limit.
  - It carries no API keys.
  - Only `/actuator/health` is exposed, without details.
  - nginx rate-limits each client IP to 10 requests/s with a burst of 40.
- **Forwarded headers.** The demo profile trusts `X-Forwarded-*`
  (`server.forward-headers-strategy=framework`). nginx overwrites all of these
  headers, and the app port is only reachable from the host itself.
- **Changing the reset time.** Edit `DEMO_RESET_CRON` in
  `deploy/demo/compose.yml` (Spring cron: `sec min hour day month weekday`),
  then run `up -d`.
