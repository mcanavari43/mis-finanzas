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

# 4.4 Clone.
sudo mkdir -p /opt/mis-finanzas
sudo chown "$USER": /opt/mis-finanzas
git clone git@github-mis-finanzas:mcanavari43/mis-finanzas.git /opt/mis-finanzas
cd /opt/mis-finanzas
git log --oneline -1
```

## 5. Build and start the container

```bash
cd /opt/mis-finanzas
docker compose -f deploy/demo/compose.yml up -d --build
# The first build downloads Maven and dependencies (a few minutes).
docker compose -f deploy/demo/compose.yml ps       # wait for "healthy"
curl -fsS http://127.0.0.1:9200/actuator/health; echo   # {"status":"UP"}
curl -fsS http://127.0.0.1:9200/dashboard | grep -c 'demo-banner'   # 1
```

## 6. Install the nginx site (without touching other sites)

```bash
cd /opt/mis-finanzas
# Refuse to overwrite anything that already exists.
test ! -e /etc/nginx/conf.d/finanzas-demo-ratelimit.conf || { echo "rate-limit snippet already exists: compare it by hand"; }
test ! -e /etc/nginx/sites-available/demo.finanzas.omnigestion.app || { echo "site already exists: compare it by hand"; }

sudo cp -n deploy/nginx/finanzas-demo-ratelimit.conf /etc/nginx/conf.d/finanzas-demo-ratelimit.conf
sudo cp -n deploy/nginx/demo.finanzas.omnigestion.app.conf /etc/nginx/sites-available/demo.finanzas.omnigestion.app
sudo ln -s /etc/nginx/sites-available/demo.finanzas.omnigestion.app /etc/nginx/sites-enabled/demo.finanzas.omnigestion.app

sudo nginx -t && sudo systemctl reload nginx
curl -fsSI http://demo.finanzas.omnigestion.app/dashboard | head -n 1   # HTTP/1.1 200
```

If `nginx -t` fails, nothing has been reloaded yet. Remove the symlink
(`sudo rm /etc/nginx/sites-enabled/demo.finanzas.omnigestion.app`), run
`sudo nginx -t` again and investigate.

## 7. TLS with Let's Encrypt

```bash
sudo certbot --nginx -d demo.finanzas.omnigestion.app --redirect
# certbot edits only this site's file: it adds the 443 listener, the
# certificate and the HTTP->HTTPS redirect, then reloads nginx.
sudo nginx -t
sudo certbot renew --dry-run
```

## 8. Verify

```bash
curl -fsSI https://demo.finanzas.omnigestion.app/dashboard | grep -iE '^(HTTP|strict-transport|content-security|x-content-type)'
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

## 9. Update

```bash
cd /opt/mis-finanzas
docker tag mis-finanzas:demo mis-finanzas:demo-previous   # keep the running image for rollback
git pull --ff-only
docker compose -f deploy/demo/compose.yml up -d --build
docker compose -f deploy/demo/compose.yml ps               # wait for "healthy"
```

A restart reseeds the demo, which is expected.

## 10. Roll back

Fastest path, back to the previous image:

```bash
cd /opt/mis-finanzas
docker tag mis-finanzas:demo-previous mis-finanzas:demo
docker compose -f deploy/demo/compose.yml up -d --no-build
```

Or rebuild a known-good commit:

```bash
cd /opt/mis-finanzas
git log --oneline -10
git checkout <good-commit>
docker compose -f deploy/demo/compose.yml up -d --build
git checkout main            # return to the branch before the next update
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
