#!/usr/bin/env bash
# Tests for export-user.sh and delete-user.sh: argument validation, the confirmation refusal, the
# container override, the output file mode and the exact docker command. docker is replaced by a
# stub on PATH, so nothing real is touched. The SQL itself is tested against a real PostgreSQL in
# GdprScriptsPostgresIT. Run from anywhere:
#
#   bash ops/gdpr/test-gdpr.sh
# shellcheck disable=SC2016  # literal $(...) strings are test inputs on purpose
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
EXPORT="${HERE}/export-user.sh"
DELETE="${HERE}/delete-user.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT

pass=0
fail=0
SECRET="pg-secret-value-123"
EXPORT_MARKER="exported-concept-must-stay-in-the-file"

# ---------- stub docker ----------
mkdir -p "${WORK}/bin"
cat >"${WORK}/bin/docker" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$STUB_DIR/docker.calls"
cat >"$STUB_DIR/docker.stdin"
if [[ -n "${STUB_STDOUT+x}" ]]; then printf '%s' "$STUB_STDOUT"; fi
exit "${STUB_RC:-0}"
STUB
chmod +x "${WORK}/bin/docker"

# ---------- helpers ----------
new_case() {
  CASE="${WORK}/case$((pass + fail))"
  mkdir -p "${CASE}/stub" "${CASE}/out"
  : >"${CASE}/stub/docker.calls"
}

# run <script> <args...> -> sets RC and OUT; stdin through INPUT, extra environment through RUN_ENV
RUN_ENV=()
INPUT=""
run() {
  set +e
  OUT="$(printf '%s' "${INPUT}" | env PATH="${WORK}/bin:${PATH}" STUB_DIR="${CASE}/stub" \
    POSTGRES_PASSWORD="${SECRET}" STUB_STDOUT="{\"concept\":\"${EXPORT_MARKER}\"}" \
    "${RUN_ENV[@]}" bash "$@" 2>&1)"
  RC=$?
  set -e
}

check() { # check <description> <condition...>
  local desc="$1"; shift
  if "$@"; then pass=$((pass + 1)); printf 'ok   %s\n' "${desc}"
  else fail=$((fail + 1)); printf 'FAIL %s\n' "${desc}"; printf '%s\n' "${OUT}" | sed 's/^/     | /'; fi
}
rc_is() { [[ "${RC}" == "$1" ]]; }
out_has() { [[ "${OUT}" == *"$1"* ]]; }
out_lacks() { [[ "${OUT}" != *"$1"* ]]; }
calls_have() { grep -qF -- "$1" "${CASE}/stub/docker.calls"; }
calls_lack() { ! grep -qF -- "$1" "${CASE}/stub/docker.calls"; }
no_docker_call() { [[ ! -s "${CASE}/stub/docker.calls" ]]; }
stdin_was() { cmp -s "$1" "${CASE}/stub/docker.stdin"; }
mode_is() { [[ "$(stat -c '%a' "$1")" == "$2" ]]; }
# Git Bash on Windows cannot store POSIX modes: there the mode check is reported as skipped.
probe="${WORK}/mode-probe"; : >"${probe}"; chmod 600 "${probe}"
if [[ "$(stat -c '%a' "${probe}")" == "600" ]]; then MODES=1; else MODES=""; fi

# ================= export-user.sh =================
new_case; RUN_ENV=(); INPUT=""
run "${EXPORT}" Person@Example.org "${CASE}/out/export.json"
check "export: writes the export" rc_is 0
check "  ... into the output file" grep -qF "${EXPORT_MARKER}" "${CASE}/out/export.json"
if [[ -n "${MODES}" ]]; then check "  ... with mode 600" mode_is "${CASE}/out/export.json" 600
else printf 'skip   ... with mode 600 (this filesystem has no POSIX modes)
'; fi
check "  ... in the production database container by default" calls_have "exec -i mis-finanzas-prod-db sh -c"
check "  ... with the container's own user and database" calls_have 'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc'
check "  ... passing the lower-cased email as a psql variable" calls_have '--set=email="$1" sh person@example.org'
check "  ... feeding it export-user.sql" stdin_was "${HERE}/export-user.sql"
check "  ... never passing a password" calls_lack "${SECRET}"
check "  ... never printing a password" out_lacks "${SECRET}"
check "  ... and never printing the exported data" out_lacks "${EXPORT_MARKER}"
check "  ... but saying where the file is" out_has "${CASE}/out/export.json"

new_case; RUN_ENV=(FINANZAS_DB_CONTAINER=mis-finanzas-staging-db); INPUT=""
run "${EXPORT}" person@example.org "${CASE}/out/export.json"
check "export: FINANZAS_DB_CONTAINER selects the staging database" calls_have "exec -i mis-finanzas-staging-db sh -c"
check "  ... and not the production one" calls_lack "mis-finanzas-prod-db"

new_case; RUN_ENV=(STUB_RC=3 STUB_STDOUT=""); INPUT=""
run "${EXPORT}" nobody@example.org "${CASE}/out/export.json"
check "export: a failing psql (unknown email) fails" rc_is 3
check "  ... and leaves no file behind" test ! -e "${CASE}/out/export.json"

new_case; RUN_ENV=(STUB_STDOUT="not json"); INPUT=""
run "${EXPORT}" person@example.org "${CASE}/out/export.json"
check "export: output that is not a JSON document fails" rc_is 1
check "  ... and leaves no file behind" test ! -e "${CASE}/out/export.json"

new_case; RUN_ENV=(); INPUT=""
printf 'previous' >"${CASE}/out/export.json"
run "${EXPORT}" person@example.org "${CASE}/out/export.json"
check "export: never overwrites an existing file" rc_is 2
check "  ... which keeps its content" grep -q previous "${CASE}/out/export.json"
check "  ... and nothing is queried" no_docker_call

new_case; RUN_ENV=(); INPUT=""
run "${EXPORT}" person@example.org "${CASE}/missing-dir/export.json"
check "export: refuses an output directory that does not exist" rc_is 2

new_case; RUN_ENV=(); INPUT=""
run "${EXPORT}" person@example.org
check "export: needs both arguments" rc_is 2
check "  ... and nothing is queried" no_docker_call

for bad in "" "not-an-email" "a@b" "a b@c.de" "a@b.c;x" "a@b.c'" 'a$(id)@b.cd' 'a@b.c"d' "a@b.c d"; do
  new_case; RUN_ENV=(); INPUT=""
  run "${EXPORT}" "${bad}" "${CASE}/out/export.json"
  check "export: rejects the email '${bad}'" rc_is 2
  check "  ... and nothing is queried" no_docker_call
done

for bad in "x;rm" "a b" '$(id)' "-x"; do
  new_case; RUN_ENV=(FINANZAS_DB_CONTAINER="${bad}"); INPUT=""
  run "${EXPORT}" person@example.org "${CASE}/out/export.json"
  check "export: rejects the container name '${bad}'" rc_is 2
  check "  ... and nothing is queried" no_docker_call
done

# ================= delete-user.sh =================
new_case; RUN_ENV=(STUB_STDOUT="NOTICE: deleted users: 1"); INPUT=$'Person@Example.org\n'
run "${DELETE}" person@example.org
check "delete: deletes after the email is typed again" rc_is 0
check "  ... in the production database container by default" calls_have "exec -i mis-finanzas-prod-db sh -c"
check "  ... passing email and confirmation as psql variables" calls_have '--set=email="$1" --set=confirm="$2" sh person@example.org person@example.org'
check "  ... feeding it delete-user.sql" stdin_was "${HERE}/delete-user.sql"
check "  ... suggesting an export first" out_has "ops/gdpr/export-user.sh person@example.org"
check "  ... asking for the confirmation" out_has "Type the email again"
check "  ... showing what psql reported" out_has "deleted users: 1"
check "  ... never passing a password" calls_lack "${SECRET}"
check "  ... never printing a password" out_lacks "${SECRET}"

new_case; RUN_ENV=(FINANZAS_DB_CONTAINER=mis-finanzas-staging-db); INPUT=$'person@example.org\n'
run "${DELETE}" person@example.org
check "delete: FINANZAS_DB_CONTAINER selects the staging database" calls_have "exec -i mis-finanzas-staging-db sh -c"
check "  ... and not the production one" calls_lack "mis-finanzas-prod-db"

for typed in $'other@example.org\n' $'\n' "" $'person@example.org.\n' $' person@example.org\n'; do
  new_case; RUN_ENV=(); INPUT="${typed}"
  run "${DELETE}" person@example.org
  check "delete: refuses the confirmation '${typed%$'\n'}'" rc_is 4
  check "  ... and nothing is run" no_docker_call
  check "  ... saying nothing was deleted" out_has "nothing was deleted"
done

new_case; RUN_ENV=(STUB_RC=3); INPUT=$'admin@example.org\n'
run "${DELETE}" admin@example.org
check "delete: a refusal from psql (last admin) fails with its exit code" rc_is 3
check "  ... saying nothing was deleted" out_has "nothing was deleted"

new_case; RUN_ENV=(); INPUT=$'person@example.org\n'
run "${DELETE}"
check "delete: needs the email" rc_is 2
check "  ... and nothing is run" no_docker_call
new_case; RUN_ENV=(); INPUT=$'person@example.org\n'
run "${DELETE}" person@example.org extra
check "delete: rejects extra arguments" rc_is 2

for bad in "" "not-an-email" "a@b" "a b@c.de" "a@b.c;x" "a@b.c'" 'a$(id)@b.cd'; do
  new_case; RUN_ENV=(); INPUT="${bad}"$'\n'
  run "${DELETE}" "${bad}"
  check "delete: rejects the email '${bad}'" rc_is 2
  check "  ... and nothing is run" no_docker_call
done

new_case; RUN_ENV=(FINANZAS_DB_CONTAINER='x;rm'); INPUT=$'person@example.org\n'
run "${DELETE}" person@example.org
check "delete: rejects an invalid container name" rc_is 2
check "  ... and nothing is run" no_docker_call

printf '\n%d passed, %d failed\n' "${pass}" "${fail}"
((fail == 0))
