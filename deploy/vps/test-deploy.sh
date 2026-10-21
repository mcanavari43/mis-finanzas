#!/usr/bin/env bash
# Tests for deploy.sh: input validation, the happy path and the rollback.
# docker and curl are replaced by stubs on PATH, so nothing real is pulled,
# started or contacted. Run from anywhere:
#
#   bash deploy/vps/test-deploy.sh
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/deploy.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

USER_LINE="octocat"
TOKEN_LINE="ghs_0123456789abcdefghijklmnopqrstuvwx"
GOOD_SHA="sha-abc1234"
PREV_SHA="sha-1111111"
pass=0
fail=0

# ---------- stubs ----------
mkdir -p "$WORK/bin"
cat >"$WORK/bin/docker" <<'EOF'
#!/usr/bin/env bash
# Records every call; `compose ... up` also records the IMAGE_TAG it ran with.
printf '%s|IMAGE_TAG=%s\n' "$*" "${IMAGE_TAG:-}" >>"$STUB_DIR/docker.calls"
if [[ "${1:-}" == "login" ]]; then cat >"$STUB_DIR/login.stdin"; fi
if [[ "${1:-}" == "compose" ]]; then printf '%s' "${IMAGE_TAG:-}" >"$STUB_DIR/running"; fi
exit 0
EOF
cat >"$WORK/bin/curl" <<'EOF'
#!/usr/bin/env bash
printf '%s
' "${@: -1}" >>"$STUB_DIR/curl.urls"
running="$(cat "$STUB_DIR/running" 2>/dev/null || true)"
if [[ -n "$running" && " ${STUB_UNHEALTHY:-} " != *" $running "* ]]; then
  echo '{"status":"UP"}'
  exit 0
fi
exit 7
EOF
# sudo: records the call and runs the command (the real one would switch to root).
cat >"$WORK/bin/sudo" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$STUB_DIR/sudo.calls"
[[ $# -eq 2 && "$1" == "-n" && "$2" == "$STUB_EXPECT_SCRIPT" ]] \
  || { echo "sudo stub: expected exactly: -n <backup script>, got: $*" >&2; exit 97; }
shift
exec "$@"
EOF
# Stand-in for backup-postgres.sh: logs the same "wrote" line the real one does.
cat >"$WORK/backup-stub.sh" <<'EOF'
#!/usr/bin/env bash
[[ $# -eq 0 ]] || { echo "backup stub: unexpected args: $*" >&2; exit 99; }
[[ -z "${STUB_BACKUP_HANG:-}" ]] || exec sleep 30
[[ -z "${STUB_BACKUP_FAIL:-}" ]] || { echo "pg_dump failed in container"; exit 3; }
echo "2026-01-01T03:30:00Z wrote ${STUB_DUMP_NAME:-finanzas-20260101-0330.dump} (1234 bytes)"
echo "2026-01-01T03:30:00Z done: 14 backup(s) kept in /var/backups/mis-finanzas"
EOF
chmod +x "$WORK/backup-stub.sh"
if ! command -v flock >/dev/null 2>&1; then
  printf '#!/usr/bin/env bash\nexit 0\n' >"$WORK/bin/flock"
fi
chmod +x "$WORK"/bin/*

# ---------- helpers ----------
# new_case: fresh app dir (with a staging compose file only), state and stub dirs.
new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/app/deploy/staging" "$CASE/state" "$CASE/stub"
  : >"$CASE/app/deploy/staging/compose.yml"
  : >"$CASE/stub/docker.calls"
}

# with_prod_compose: also provide deploy/prod/compose.yml in the current case.
with_prod_compose() {
  mkdir -p "$CASE/app/deploy/prod"
  : >"$CASE/app/deploy/prod/compose.yml"
}

# with_staging_compose: also provide deploy/staging/compose.yml in the current case.
with_staging_compose() {
  mkdir -p "$CASE/app/deploy/staging"
  : >"$CASE/app/deploy/staging/compose.yml"
}

# run_deploy <ssh command> <stdin> -> sets RC and OUT
run_deploy() {
  set +e
  OUT="$(printf '%s' "$2" | env \
    PATH="$WORK/bin:$PATH" \
    STUB_DIR="$CASE/stub" \
    STUB_UNHEALTHY="${STUB_UNHEALTHY:-}" \
    SSH_ORIGINAL_COMMAND="$1" \
    FINANZAS_DEPLOY_APP_DIR="$CASE/app" \
    FINANZAS_DEPLOY_STATE_DIR="$CASE/state" \
    FINANZAS_DEPLOY_LOG_FILE="$CASE/log/deploy.log" \
    FINANZAS_DEPLOY_BACKUP_SCRIPT="$WORK/backup-stub.sh" \
    STUB_EXPECT_SCRIPT="$WORK/backup-stub.sh" \
    FINANZAS_DEPLOY_BACKUP_TIMEOUT="${FINANZAS_DEPLOY_BACKUP_TIMEOUT:-30}" \
    FINANZAS_DEPLOY_HEALTH_TIMEOUT=2 \
    FINANZAS_DEPLOY_HEALTH_INTERVAL=1 \
    bash "$SCRIPT" 2>&1)"
  RC=$?
  set -e
}

check() { # check <description> <condition...>
  local desc="$1"; shift
  if "$@"; then
    pass=$((pass + 1)); printf 'ok   %s\n' "$desc"
  else
    fail=$((fail + 1)); printf 'FAIL %s\n' "$desc"; printf '%s\n' "$OUT" | sed 's/^/     | /'
  fi
}
no_docker_calls() { [[ ! -s "$CASE/stub/docker.calls" ]]; }
rc_is() { [[ "$RC" == "$1" ]]; }

CREDS="$USER_LINE"$'\n'"$TOKEN_LINE"$'\n'

# ---------- rejected input: never reaches docker ----------
rejected=(
  ""
  "bash"
  "deploy"
  "deploy staging"
  "deploy stage $GOOD_SHA"
  "deploy Staging $GOOD_SHA"
  "deploy staging-x $GOOD_SHA"
  "deploy staging abc1234"
  "deploy staging sha-ABC1234"
  "deploy staging sha-abc123"
  "deploy staging sha-$(printf 'a%.0s' {1..41})"
  "deploy staging $GOOD_SHA extra"
  "deploy  staging $GOOD_SHA"
  "deploy staging $GOOD_SHA; rm -rf /"
  "deploy staging \$(id)"
  "deploy staging sha-abc1234\`id\`"
  "deploy staging $GOOD_SHA && id"
  $'deploy staging sha-abc1234\nid'
  " deploy staging $GOOD_SHA"
)
for cmd in "${rejected[@]}"; do
  new_case
  run_deploy "$cmd" "$CREDS"
  check "rejects $(printf '%q' "$cmd")" rc_is 2
  check "  ... without calling docker" no_docker_calls
done

new_case
run_deploy "deploy staging $GOOD_SHA" ""
check "rejects missing credentials on stdin" rc_is 2
check "  ... without calling docker" no_docker_calls

new_case
run_deploy "deploy staging $GOOD_SHA" "bad user!"$'\n'"$TOKEN_LINE"$'\n'
check "rejects an invalid registry user" rc_is 2

new_case
run_deploy "deploy staging $GOOD_SHA" "$USER_LINE"$'\n'"short"$'\n'
check "rejects an invalid token" rc_is 2

new_case
run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "refuses prod while deploy/prod/compose.yml is missing" rc_is 3
check "  ... with a clear message" grep -q "refusing to deploy prod" <<<"$OUT"
check "  ... without calling docker" no_docker_calls

# ---------- happy path ----------
new_case
run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "deploys staging on a valid command" rc_is 0
check "  ... logs in with the token from stdin" grep -qx "$TOKEN_LINE" "$CASE/stub/login.stdin"
check "  ... logs in as the given user" grep -q "^login ghcr.io -u $USER_LINE --password-stdin" "$CASE/stub/docker.calls"
check "  ... pulls the tagged image" grep -q "^pull ghcr.io/mcanavari43/mis-finanzas:$GOOD_SHA|" "$CASE/stub/docker.calls"
check "  ... runs compose with IMAGE_TAG" grep -q "^compose -f $CASE/app/deploy/staging/compose.yml up -d --no-build --pull never|IMAGE_TAG=$GOOD_SHA" "$CASE/stub/docker.calls"
check "  ... logs out at the end" bash -c "tail -n 1 '$CASE/stub/docker.calls' | grep -q '^logout ghcr.io'"
check "  ... records the deployed tag" grep -qx "$GOOD_SHA" "$CASE/state/staging.tag"
check "  ... never writes the token to the log" bash -c "! grep -q '$TOKEN_LINE' '$CASE/log/deploy.log'"
check "  ... logs the run" grep -q "SUCCESS: staging is healthy on $GOOD_SHA" "$CASE/log/deploy.log"
check "  ... health-checks the staging port 9204" grep -qx "http://127.0.0.1:9204/actuator/health" "$CASE/stub/curl.urls"

# GitHub now mints GITHUB_TOKEN as a ghs_-prefixed JWT (~520 chars, two dots).
new_case
JWT_TOKEN="ghs_$(printf 'a%.0s' {1..300}).$(printf 'b%.0s' {1..150}).$(printf 'c%.0s' {1..60})"
run_deploy "deploy staging $GOOD_SHA" "$USER_LINE"$'\n'"$JWT_TOKEN"$'\n'
check "accepts a long JWT-format token" rc_is 0
check "  ... logs in with that token" grep -qx "$JWT_TOKEN" "$CASE/stub/login.stdin"

new_case
HUGE_TOKEN="ghs_$(printf 'a%.0s' {1..4100})"
run_deploy "deploy staging $GOOD_SHA" "$USER_LINE"$'\n'"$HUGE_TOKEN"$'\n'
check "rejects a token longer than 4096 characters" rc_is 2
check "  ... without calling docker" no_docker_calls

# ---------- prod: the personal instance ----------
new_case
with_prod_compose
run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "deploys prod once deploy/prod/compose.yml exists" rc_is 0
check "  ... runs the prod compose file with IMAGE_TAG" grep -q "^compose -f $CASE/app/deploy/prod/compose.yml up -d --no-build --pull never|IMAGE_TAG=$GOOD_SHA" "$CASE/stub/docker.calls"
check "  ... never touches the staging compose file" bash -c "! grep -q 'deploy/staging/compose.yml' '$CASE/stub/docker.calls'"
check "  ... health-checks the prod port 9201" grep -qx "http://127.0.0.1:9201/actuator/health" "$CASE/stub/curl.urls"
check "  ... records the tag under prod, not staging" bash -c "grep -qx '$GOOD_SHA' '$CASE/state/prod.tag' && [[ ! -e '$CASE/state/staging.tag' ]]"

new_case
with_prod_compose
printf '%s
' "$PREV_SHA" >"$CASE/state/prod.tag"
printf '%s
' "sha-2222222" >"$CASE/state/staging.tag"
STUB_UNHEALTHY="$GOOD_SHA" run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "rolls prod back to its own previous tag" rc_is 6
check "  ... using the prod tag, not the staging one" grep -q "^compose -f $CASE/app/deploy/prod/compose.yml .*|IMAGE_TAG=$PREV_SHA" "$CASE/stub/docker.calls"
check "  ... keeps the prod tag recorded" grep -qx "$PREV_SHA" "$CASE/state/prod.tag"

# The Pipeline has no browser E2E for prod: this health wait is its only
# check, so an unhealthy prod must always end in a non-zero exit.
new_case
with_prod_compose
STUB_UNHEALTHY="$GOOD_SHA" run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "fails an unhealthy first prod deploy (no rollback target)" rc_is 5
check "  ... records no prod tag" bash -c "[[ ! -e '$CASE/state/prod.tag' ]]"

new_case
with_prod_compose
printf '%s
' "$PREV_SHA" >"$CASE/state/prod.tag"
STUB_UNHEALTHY="$GOOD_SHA $PREV_SHA" run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "fails when prod and its rollback are both unhealthy" rc_is 7
check "  ... still logs out" bash -c "tail -n 1 '$CASE/stub/docker.calls' | grep -q '^logout ghcr.io'"

# ---------- prod: mandatory pre-deploy backup ----------
new_prod_case() { new_case; with_prod_compose; : >"$CASE/stub/sudo.calls"; }
no_sudo_calls() { [[ ! -s "$CASE/stub/sudo.calls" ]]; }
# Line numbers of two log messages: the backup must be confirmed strictly before the registry login.
backup_before_login() {
  local b l
  b="$(grep -n 'pre-deploy backup OK' "$CASE/log/deploy.log" | head -n 1 | cut -d: -f1)"
  l="$(grep -n 'logged in to ghcr.io' "$CASE/log/deploy.log" | head -n 1 | cut -d: -f1)"
  [[ -n "$b" && -n "$l" ]] && ((b < l))
}

new_prod_case
run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "prod: backup, then deploy, succeeds" rc_is 0
check "  ... runs the backup through 'sudo -n <path>' with no arguments" grep -qxF -- "-n $WORK/backup-stub.sh" "$CASE/stub/sudo.calls"
check "  ... logs the dump file name" grep -q "pre-deploy backup OK: finanzas-20260101-0330.dump" "$CASE/log/deploy.log"
check "  ... backs up before logging in or pulling" backup_before_login
check "  ... still deploys the image" grep -q "^pull ghcr.io/mcanavari43/mis-finanzas:$GOOD_SHA|" "$CASE/stub/docker.calls"
check "  ... and the credentials were not eaten by the backup" grep -qx "$TOKEN_LINE" "$CASE/stub/login.stdin"

new_prod_case
STUB_BACKUP_FAIL=1 run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "prod: aborts when the backup fails" rc_is 8
check "  ... with a clear message" grep -q "refusing to deploy prod without a fresh backup" <<<"$OUT"
check "  ... before any docker command" no_docker_calls
check "  ... recording no deployed tag" bash -c "[[ ! -e '$CASE/state/prod.tag' ]]"

new_prod_case
STUB_BACKUP_HANG=1 FINANZAS_DEPLOY_BACKUP_TIMEOUT=1 run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "prod: aborts when the backup hangs past the timeout" rc_is 8
check "  ... saying it timed out" grep -q "timed out after 1s" <<<"$OUT"
check "  ... before any docker command" no_docker_calls

new_prod_case
STUB_DUMP_NAME="whatever.txt" run_deploy "deploy prod $GOOD_SHA" "$CREDS"
check "prod: aborts when the backup reports no valid dump name" rc_is 8
check "  ... before any docker command" no_docker_calls

new_case
with_staging_compose
: >"$CASE/stub/sudo.calls"
run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "staging: deploys without any backup" rc_is 0
check "  ... never calls sudo" no_sudo_calls

# ---------- staging: the pre-production instance ----------
new_case
rm -f "$CASE/app/deploy/staging/compose.yml"
run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "refuses staging while deploy/staging/compose.yml is missing" rc_is 3
check "  ... with a clear message" grep -q "refusing to deploy staging" <<<"$OUT"
check "  ... without calling docker" no_docker_calls

new_case
with_staging_compose
run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "deploys staging once deploy/staging/compose.yml exists" rc_is 0
check "  ... runs the staging compose file with IMAGE_TAG" grep -q "^compose -f $CASE/app/deploy/staging/compose.yml up -d --no-build --pull never|IMAGE_TAG=$GOOD_SHA" "$CASE/stub/docker.calls"
check "  ... never touches the prod compose file" bash -c "! grep -q 'deploy/prod/compose.yml' '$CASE/stub/docker.calls'"
check "  ... health-checks the staging port 9204" grep -qx "http://127.0.0.1:9204/actuator/health" "$CASE/stub/curl.urls"
check "  ... records the tag under staging only" bash -c "grep -qx '$GOOD_SHA' '$CASE/state/staging.tag' && [[ ! -e '$CASE/state/prod.tag' ]]"
check "  ... logs the run" grep -q "SUCCESS: staging is healthy on $GOOD_SHA" "$CASE/log/deploy.log"

new_case
with_staging_compose
with_prod_compose
printf '%s
' "$PREV_SHA" >"$CASE/state/staging.tag"
printf '%s
' "sha-3333333" >"$CASE/state/prod.tag"
STUB_UNHEALTHY="$GOOD_SHA" run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "rolls staging back to its own previous tag" rc_is 6
check "  ... using the staging tag, not the prod one" grep -q "^compose -f $CASE/app/deploy/staging/compose.yml .*|IMAGE_TAG=$PREV_SHA" "$CASE/stub/docker.calls"
check "  ... keeps the staging tag recorded" grep -qx "$PREV_SHA" "$CASE/state/staging.tag"
check "  ... leaves the prod tag alone" grep -qx "sha-3333333" "$CASE/state/prod.tag"

# ---------- failed health check with a previous tag: roll back ----------
new_case
printf '%s\n' "$PREV_SHA" >"$CASE/state/staging.tag"
STUB_UNHEALTHY="$GOOD_SHA" run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "fails when the new tag is unhealthy" rc_is 6
check "  ... rolls back to the previous tag" grep -q "IMAGE_TAG=$PREV_SHA" "$CASE/stub/docker.calls"
check "  ... keeps the previous tag recorded" grep -qx "$PREV_SHA" "$CASE/state/staging.tag"
check "  ... still logs out" bash -c "tail -n 1 '$CASE/stub/docker.calls' | grep -q '^logout ghcr.io'"

# ---------- failed health check without a previous tag ----------
new_case
STUB_UNHEALTHY="$GOOD_SHA" run_deploy "deploy staging $GOOD_SHA" "$CREDS"
check "fails without a rollback target" rc_is 5
check "  ... records nothing" bash -c "[[ ! -e '$CASE/state/staging.tag' ]]"

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
