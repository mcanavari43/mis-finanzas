# Deploying the public demo

Runbook for **https://demo.finanzas.omnigestion.app**, the public demo with
fictitious data that resets every night. The interim personal instance on
https://finanzas.omnigestion.app is in section 13; the future multi-user
instance is not covered here.

## What you get

| Piece | Where |
|---|---|
| Container `mis-finanzas-demo` (profile `demo`, in-memory H2, no API keys) | `deploy/demo/compose.yml` |
| Published port | `127.0.0.1:9200` (loopback only) |
| Port of the personal instance (section 13) | `127.0.0.1:9201`, do not use it for anything else |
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
- Add an expense: saving works, which proves the CSRF token and the forwarded
  headers work behind the proxy.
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

Prod is the interim personal instance (section 13, port 9201). The VPS
refuses prod with a clear message until its checkout contains
`deploy/prod/compose.yml`.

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
APP_ADMIN_PASSWORD=...
```

The app creates that admin at startup, only while it has no accounts at all
(once any account exists the variables are ignored, so they can stay). The
password must be 12-64 characters (at most 72 bytes), different from the
email and not a common password; generate it with Bitwarden. A malformed
email or a weak password stops the container with a message naming the
variable (never the value). If the variables are missing the container still
starts and logs a warning, but nobody can log in (the login form sits behind
nginx basic auth). The tenant-ownership migration (V5) gives every existing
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
curl -sI "$U/dashboard" | grep -i -E 'strict-transport|content-security|x-content-type'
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
changes and that image will refuse to start on this database. **Before**
deploying any multi-user image here, export the H2 data with the S7 export
runbook from the multi-user work (not in this repository yet), and take a
fresh manual backup. Leave `PROD_PIPELINE_ENABLED` unset while this instance
runs, so nothing deploys to it by accident.

Also set `APP_ADMIN_EMAIL` and `APP_ADMIN_PASSWORD` in `deploy/prod/.env`
(13.2) before that first deploy: they create the owner account, and without
them there is no way to sign in.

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
- nginx access logs record the query string of `/register?token=...` and
  `/reset?token=...`. Strip the query string for those two paths from the access
  log format (S7 of the multi-user rollout ships the nginx notes).
- The reset page itself arrives with the next slice; until then reset links can
  be created and revoked but not redeemed.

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
