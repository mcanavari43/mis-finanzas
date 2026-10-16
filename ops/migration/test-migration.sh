#!/usr/bin/env bash
# Tests for copy-h2.sh and import.sh: argument validation, the safety refusals
# and the exact docker commands they build. docker is replaced by a stub on
# PATH, so nothing real is touched. Run from anywhere:
#
#   bash ops/migration/test-migration.sh
# shellcheck disable=SC2016  # literal $(...) strings are test inputs on purpose
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COPY="$HERE/copy-h2.sh"
IMPORT="$HERE/import.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

pass=0
fail=0
SECRET="pg-secret-value-123"

# ---------- stub docker ----------
mkdir -p "$WORK/bin"
cat >"$WORK/bin/docker" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$STUB_DIR/docker.calls"
case "$1" in
  ps) [[ -n "${STUB_OLD_RUNNING:-}" ]] && echo abc123; exit 0 ;;
  volume) [[ -z "${STUB_NO_VOLUME:-}" ]]; exit $? ;;
  inspect) echo "${STUB_DB_HEALTH:-healthy}"; exit 0 ;;
  run)
    # copy-h2.sh: emulate the copy by creating the file in the --volume ...:/out directory.
    if [[ "$*" == *"--entrypoint sh"* ]]; then
      out="$(printf '%s\n' "$@" | grep ':/out$' | head -n 1)"
      printf 'H2-FILE' >"${out%:/out}/expenses.mv.db"
    fi
    exit 0 ;;
esac
exit 0
STUB
chmod +x "$WORK/bin/docker"

# ---------- helpers ----------
new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/stub" "$CASE/work"
  : >"$CASE/stub/docker.calls"
  cat >"$CASE/env" <<ENV
POSTGRES_DB=finanzas
POSTGRES_USER=finanzas
POSTGRES_PASSWORD='$SECRET'
APP_ADMIN_EMAIL=Owner@Example.org
APP_MASTER_KEY=master-key-must-never-be-used
ENV
}

# run <script> <args...> -> sets RC and OUT; extra environment through RUN_ENV (array)
RUN_ENV=()
run() {
  set +e
  OUT="$(env PATH="$WORK/bin:$PATH" STUB_DIR="$CASE/stub" FINANZAS_ENV_FILE="$CASE/env" \
    "${RUN_ENV[@]}" bash "$@" 2>&1)"
  RC=$?
  set -e
}

check() { # check <description> <condition...>
  local desc="$1"; shift
  if "$@"; then pass=$((pass + 1)); printf 'ok   %s\n' "$desc"
  else fail=$((fail + 1)); printf 'FAIL %s\n' "$desc"; printf '%s\n' "$OUT" | sed 's/^/     | /'; fi
}
rc_is() { [[ "$RC" == "$1" ]]; }
out_has() { [[ "$OUT" == *"$1"* ]]; }
calls_have() { grep -qF -- "$1" "$CASE/stub/docker.calls"; }
calls_lack() { ! grep -qF -- "$1" "$CASE/stub/docker.calls"; }
no_run_call() { ! grep -q '^run ' "$CASE/stub/docker.calls"; }
no_relative_out() { [[ ! -e relative/out ]]; }

IMG=ghcr.io/mcanavari43/mis-finanzas:sha-abc1234

# ================= copy-h2.sh =================
new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG")
run "$COPY" "$CASE/work/out"
check "copy-h2: copies the H2 file when the old container is stopped" rc_is 0
check "  ... the copy exists" test -s "$CASE/work/out/expenses.mv.db"
check "  ... the volume is mounted read-only" calls_have "--volume mis-finanzas-prod-data:/data:ro"
check "  ... and a checksum is printed" out_has "expenses.mv.db"

new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG" STUB_OLD_RUNNING=1)
run "$COPY" "$CASE/work/out"
check "copy-h2: refuses while the old container is running" rc_is 3
check "  ... without starting any container" no_run_call
check "  ... and says how to stop it" out_has "docker stop mis-finanzas-prod"

new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG" STUB_NO_VOLUME=1)
run "$COPY" "$CASE/work/out"
check "copy-h2: refuses a missing volume" rc_is 3

new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG")
mkdir -p "$CASE/work/out"; printf 'previous' >"$CASE/work/out/expenses.mv.db"
run "$COPY" "$CASE/work/out"
check "copy-h2: never overwrites an earlier copy" rc_is 3
check "  ... which keeps its content" grep -q previous "$CASE/work/out/expenses.mv.db"

new_case; RUN_ENV=()
run "$COPY" "$CASE/work/out"
check "copy-h2: needs FINANZAS_APP_IMAGE" rc_is 2
new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG")
run "$COPY"
check "copy-h2: needs the work directory argument" rc_is 2

# ================= import.sh =================
prepare_work() { printf 'H2-FILE' >"$CASE/work/expenses.mv.db"; }

new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" dry-run "$CASE/work"
check "import: a dry run passes --dry-run to the importer" calls_have "PropertiesLauncher --dry-run"
check "  ... on the new image" calls_have "$IMG"
check "  ... over the internal database network" calls_have "--network mis-finanzas-prod_db"
check "  ... against the database service" calls_have "TARGET_URL=jdbc:postgresql://postgres:5432/finanzas"
check "  ... as the stack's owner account" calls_have "OWNER_EMAIL=Owner@Example.org"
check "  ... passing the password by name only" calls_have "--env TARGET_PASSWORD "
check "  ... never on the command line" calls_lack "$SECRET"
check "  ... and never any other secret from the file" calls_lack "master-key-must-never-be-used"
check "  ... exiting 0" rc_is 0

new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" apply "$CASE/work"
check "import: apply passes --apply" calls_have "PropertiesLauncher --apply"

new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234 OWNER_EMAIL=other@example.org)
run "$IMPORT" apply "$CASE/work"
check "import: OWNER_EMAIL overrides the owner" calls_have "OWNER_EMAIL=other@example.org"

new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234 STUB_DB_HEALTH=starting)
run "$IMPORT" apply "$CASE/work"
check "import: refuses while the database is not healthy" rc_is 3
check "  ... without starting the importer" no_run_call

for bad in "" "latest" "sha-XYZ" "sha-abc" "main"; do
  new_case; prepare_work; RUN_ENV=(IMAGE_TAG="$bad")
  run "$IMPORT" apply "$CASE/work"
  check "import: rejects IMAGE_TAG='$bad'" rc_is 2
  check "  ... without starting a container" no_run_call
done

new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" both "$CASE/work"
check "import: rejects an unknown mode" rc_is 2
new_case; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" apply "$CASE/work"
check "import: needs the copied H2 file" rc_is 2
new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
sed -i '/^POSTGRES_PASSWORD=/d' "$CASE/env"
run "$IMPORT" apply "$CASE/work"
check "import: refuses a settings file without the database password" rc_is 2
new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" apply
check "import: needs both arguments" rc_is 2

# ---------- resource cap and operator input validation ----------
# set_env <KEY> <value>: replaces one line of the case's settings file.
set_env() { grep -v "^$1=" "$CASE/env" >"$CASE/env.tmp" || true; printf '%s=%s\n' "$1" "$2" >>"$CASE/env.tmp"; mv "$CASE/env.tmp" "$CASE/env"; }

new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" apply "$CASE/work"
check "import: caps the importer container at 512 MB" calls_have "--memory 512m"

for bad in "fin;x" "a b" "fin'x" 'fin$(id)' "fin/x"; do
  new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
  set_env POSTGRES_DB "$bad"
  run "$IMPORT" apply "$CASE/work"
  check "import: rejects POSTGRES_DB='$bad'" rc_is 2
  check "  ... without starting a container" no_run_call
done
for bad in "us;er" "us er" 'us$(id)'; do
  new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
  set_env POSTGRES_USER "$bad"
  run "$IMPORT" apply "$CASE/work"
  check "import: rejects POSTGRES_USER='$bad'" rc_is 2
done
for bad in "a@b.c;x" "a b@c.d" "a@b.c'" 'a@b.c$(id)' "not-an-email"; do
  new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234 OWNER_EMAIL="$bad")
  run "$IMPORT" apply "$CASE/work"
  check "import: rejects OWNER_EMAIL='$bad'" rc_is 2
  check "  ... without starting a container" no_run_call
done
new_case; prepare_work; RUN_ENV=(IMAGE_TAG=sha-abc1234)
run "$IMPORT" apply "relative/work"
check "import: rejects a relative work directory" rc_is 2
new_case; RUN_ENV=(IMAGE_TAG=sha-abc1234)
mkdir -p "$CASE/work dir;x"
printf 'H2' >"$CASE/work dir;x/expenses.mv.db"
run "$IMPORT" apply "$CASE/work dir;x"
check "import: rejects a work directory with spaces or semicolons" rc_is 2
check "  ... without starting a container" no_run_call

new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG")
run "$COPY" "relative/out"
check "copy-h2: rejects a relative work directory" rc_is 2
check "  ... without creating it under the current directory" no_relative_out
new_case; RUN_ENV=(FINANZAS_APP_IMAGE="$IMG")
run "$COPY" "$CASE/work;x"
check "copy-h2: rejects a work directory with a semicolon" rc_is 2
check "  ... without starting a container" no_run_call

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
