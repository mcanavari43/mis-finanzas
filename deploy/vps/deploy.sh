#!/usr/bin/env bash
# Forced-command deploy entry point for the `finanzas-deploy` SSH user.
#
# Installed root-owned at /opt/mis-finanzas-deploy/deploy.sh and bound to the
# GitHub Actions key in ~finanzas-deploy/.ssh/authorized_keys:
#
#   restrict,command="/opt/mis-finanzas-deploy/deploy.sh" ssh-ed25519 AAAA... github-actions
#
# authorized_keys, ~/.ssh and the home directory are root-owned, so this
# docker-group user cannot loosen its own key restrictions.
#
# The only accepted command (in SSH_ORIGINAL_COMMAND) is:
#
#   deploy <dev|staging|prod> sha-<7..40 lowercase hex>
#
#   dev     -> deploy/demo/compose.yml,    health on 127.0.0.1:9200 (public demo)
#   staging -> deploy/staging/compose.yml, health on 127.0.0.1:9204 (pre-production)
#   prod    -> deploy/prod/compose.yml,    health on 127.0.0.1:9201 (production)
#
# stdin carries two lines, never stored on disk outside a per-run temp dir:
#   1. the GitHub username to log in to GHCR with (github.actor)
#   2. the short-lived GITHUB_TOKEN of the workflow run (packages: read)
#
# Prod only: before anything else it takes a fresh database backup through the
# root-owned backup-postgres.sh (sudo -n, no arguments; a failed backup aborts the
# deploy, deploy/README.md 14.6).
#
# Flow: validate -> [prod: backup] -> docker login (throwaway DOCKER_CONFIG) -> pull ->
# compose up with IMAGE_TAG -> wait for /actuator/health on the env's loopback
# port -> record the tag. On a failed health check it rolls back to the
# previously recorded tag. It always logs out and deletes the credentials.
#
# Nothing from the input is ever passed to eval or a shell: it is matched
# against a strict regex and only the captured groups are used.
set -euo pipefail
umask 077

readonly IMAGE_REPO="ghcr.io/mcanavari43/mis-finanzas"
readonly REGISTRY="ghcr.io"

# Paths can be overridden for tests only. sshd does not pass arbitrary client
# environment variables (Ubuntu's AcceptEnv is LANG LC_*), so a remote caller
# cannot set these.
readonly APP_DIR="${FINANZAS_DEPLOY_APP_DIR:-/opt/mis-finanzas}"
readonly STATE_DIR="${FINANZAS_DEPLOY_STATE_DIR:-/var/lib/mis-finanzas-deploy}"
readonly LOG_FILE="${FINANZAS_DEPLOY_LOG_FILE:-/var/log/mis-finanzas-deploy/deploy.log}"
readonly HEALTH_TIMEOUT="${FINANZAS_DEPLOY_HEALTH_TIMEOUT:-180}"
readonly HEALTH_INTERVAL="${FINANZAS_DEPLOY_HEALTH_INTERVAL:-5}"

# Prod pre-deploy backup: run through `sudo -n`, fixed path, no arguments.
readonly BACKUP_SCRIPT="${FINANZAS_DEPLOY_BACKUP_SCRIPT:-/opt/mis-finanzas-deploy/backup-postgres.sh}"
# timeout wraps sudo (not the other way round) so the sudoers entry stays "this script, no arguments".
readonly BACKUP_TIMEOUT="${FINANZAS_DEPLOY_BACKUP_TIMEOUT:-900}"

# Log every run: everything this script prints goes to the caller and the log.
mkdir -p "$(dirname "$LOG_FILE")"
exec > >(tee -a "$LOG_FILE") 2>&1

RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)-$$"
log() { printf '%s [%s] %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$RUN_ID" "$*"; }
die() { log "ERROR: $*"; exit "${2:-1}"; }

# ---------- 1. Validate the command ----------
raw_command="${SSH_ORIGINAL_COMMAND:-}"
# %q neutralises control characters so a hostile command cannot forge log lines.
log "run requested: $(printf '%q' "$raw_command")"

if [[ ! "$raw_command" =~ ^deploy\ (dev|staging|prod)\ (sha-[0-9a-f]{7,40})$ ]]; then
  die "rejected: expected 'deploy <dev|staging|prod> sha-<7..40 hex>'" 2
fi
readonly ENV_NAME="${BASH_REMATCH[1]}"
readonly TAG="${BASH_REMATCH[2]}"

case "$ENV_NAME" in
  dev)     readonly COMPOSE_DIR="demo";    readonly PORT=9200 ;;
  staging) readonly COMPOSE_DIR="staging"; readonly PORT=9204 ;;
  prod)    readonly COMPOSE_DIR="prod";    readonly PORT=9201 ;;
esac
readonly COMPOSE_FILE="$APP_DIR/deploy/$COMPOSE_DIR/compose.yml"

if [[ ! -f "$COMPOSE_FILE" ]]; then
  if [[ "$ENV_NAME" == "prod" ]]; then
    die "refusing to deploy prod: $COMPOSE_FILE does not exist yet. Pull main into $APP_DIR first (deploy/README.md, \"Personal instance (interim)\")." 3
  fi
  if [[ "$ENV_NAME" == "staging" ]]; then
    die "refusing to deploy staging: $COMPOSE_FILE does not exist yet. Pull main into $APP_DIR first (deploy/README.md, section 15)." 3
  fi
  die "compose file not found: $COMPOSE_FILE" 3
fi

# ---------- 2. Read the registry credentials from stdin ----------
registry_user=""
registry_token=""
IFS= read -r -t 10 registry_user || true
IFS= read -r -t 10 registry_token || true
if [[ ! "$registry_user" =~ ^[A-Za-z0-9][A-Za-z0-9-]{0,38}(\[bot\])?$ ]]; then
  die "rejected: missing or invalid registry user on stdin" 2
fi
# GITHUB_TOKEN is now a ~520-character JWT and may grow again. The length is checked
# apart from the charset because bash regex bounds cannot exceed 255 (RE_DUP_MAX).
if [[ ! "$registry_token" =~ ^[A-Za-z0-9_.-]+$ ]] \
    || (( ${#registry_token} < 20 || ${#registry_token} > 4096 )); then
  die "rejected: missing or invalid registry token on stdin" 2
fi

# ---------- 3. One deploy at a time, per host ----------
mkdir -p "$STATE_DIR"
exec 9>"$STATE_DIR/lock"
flock -w 600 9 || die "another deploy is still running" 4

readonly STATE_FILE="$STATE_DIR/$ENV_NAME.tag"
previous_tag=""
if [[ -f "$STATE_FILE" ]]; then
  previous_tag="$(<"$STATE_FILE")"
  [[ "$previous_tag" =~ ^sha-[0-9a-f]{7,40}$ ]] || previous_tag=""
fi
log "env=$ENV_NAME tag=$TAG previous=${previous_tag:-none} compose=$COMPOSE_FILE port=$PORT"

# ---------- 3b. Prod only: a fresh database backup before touching anything ----------
# Mandatory: without a fresh, verified dump the deploy stops before any docker command.
# backup-postgres.sh needs root (the dumps directory is root-only), hence a sudoers entry
# for exactly this path with no arguments (deploy/README.md, 14.6).
if [[ "$ENV_NAME" == "prod" ]]; then
  log "prod: taking a fresh database backup before touching anything"
  # </dev/null: the backup must not consume the credentials still on our stdin.
  backup_rc=0
  backup_out="$(timeout "$BACKUP_TIMEOUT" sudo -n "$BACKUP_SCRIPT" </dev/null 2>&1)" || backup_rc=$?
  if ((backup_rc != 0)); then
    printf '%s\n' "$backup_out" | tail -n 5 | sed 's/^/  backup: /'
    why="exit $backup_rc"; ((backup_rc != 124)) || why="timed out after ${BACKUP_TIMEOUT}s"
    die "pre-deploy backup failed ($why); refusing to deploy prod without a fresh backup" 8
  fi
  printf '%s\n' "$backup_out" | sed 's/^/  backup: /'
  dump_name="$(printf '%s\n' "$backup_out" | sed -n 's/^.* wrote \(finanzas-[0-9]\{8\}-[0-9]\{4\}\.dump\) (.*/\1/p' | tail -n 1)"
  [[ -n "$dump_name" ]] || die "pre-deploy backup did not report the dump it wrote; refusing to deploy prod" 8
  log "pre-deploy backup OK: $dump_name"
fi

# Credentials live in a throwaway Docker config that is deleted on exit, so
# they never persist even if `docker logout` fails.
DOCKER_CONFIG="$(mktemp -d)"
export DOCKER_CONFIG
# shellcheck disable=SC2317,SC2329  # invoked by the EXIT trap below (code differs by shellcheck version)
cleanup() {
  docker logout "$REGISTRY" >/dev/null 2>&1 || true
  rm -rf "$DOCKER_CONFIG"
  log "logged out of $REGISTRY"
}
trap cleanup EXIT

printf '%s' "$registry_token" | docker login "$REGISTRY" -u "$registry_user" --password-stdin >/dev/null
unset registry_token
log "logged in to $REGISTRY as $registry_user"

# ---------- 4. Deploy ----------
compose_up() {
  local tag="$1"
  IMAGE_TAG="$tag" docker compose -f "$COMPOSE_FILE" up -d --no-build --pull never
}

wait_healthy() {
  local deadline=$((SECONDS + HEALTH_TIMEOUT))
  while ((SECONDS < deadline)); do
    if curl -fsS --max-time 5 "http://127.0.0.1:$PORT/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    sleep "$HEALTH_INTERVAL"
  done
  return 1
}

docker pull "$IMAGE_REPO:$TAG"
compose_up "$TAG"
log "started $IMAGE_REPO:$TAG, waiting up to ${HEALTH_TIMEOUT}s for 127.0.0.1:$PORT/actuator/health"

if wait_healthy; then
  printf '%s\n' "$TAG" >"$STATE_FILE"
  log "SUCCESS: $ENV_NAME is healthy on $TAG"
  exit 0
fi

log "health check failed for $TAG"
if [[ -z "$previous_tag" || "$previous_tag" == "$TAG" ]]; then
  die "no previous tag to roll back to; $ENV_NAME is left on $TAG" 5
fi

log "rolling back $ENV_NAME to $previous_tag"
docker pull "$IMAGE_REPO:$previous_tag" || true
compose_up "$previous_tag"
if wait_healthy; then
  die "deploy of $TAG failed; rolled back to $previous_tag (healthy)" 6
fi
die "deploy of $TAG failed and rollback to $previous_tag is unhealthy too" 7
