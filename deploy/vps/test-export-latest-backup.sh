#!/usr/bin/env bash
# Tests for export-latest-backup.sh: it runs the backup, then streams only the
# newest dump on stdout (logs stay on stderr). backup-postgres.sh is a stub.
#
#   bash deploy/vps/test-export-latest-backup.sh
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/export-latest-backup.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
pass=0
fail=0

# Stub backup: records that it ran and writes a new dump unless told to fail.
cat >"$WORK/backup-stub.sh" <<'STUB'
#!/usr/bin/env bash
[[ $# -eq 0 ]] || { echo "backup stub: unexpected args: $*" >&2; exit 99; }
echo ran >>"$FINANZAS_BACKUP_DIR/../backup.ran"
echo "backup log line"
[[ -z "${STUB_FAIL:-}" ]] || exit 1
[[ -n "${STUB_NO_NEW:-}" ]] || printf 'PGDMP-NEW' >"$FINANZAS_BACKUP_DIR/finanzas-20260102-0330.dump"
STUB
chmod +x "$WORK/backup-stub.sh"

new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/backups"
  printf 'PGDMP-OLD' >"$CASE/backups/finanzas-20260101-0330.dump"
  touch -d "2 hours ago" "$CASE/backups/finanzas-20260101-0330.dump"
  printf 'junk' >"$CASE/backups/finanzas-manual.dump"
}

run_export() {
  set +e
  env FINANZAS_EXPORT_BACKUP_SCRIPT="$WORK/backup-stub.sh" FINANZAS_BACKUP_DIR="$CASE/backups" "$@" \
    bash "$SCRIPT" >"$CASE/stdout" 2>"$CASE/stderr" </dev/null
  RC=$?
  set -e
}
check() {
  local desc="$1"; shift
  if "$@"; then pass=$((pass + 1)); printf 'ok   %s\n' "$desc"
  else fail=$((fail + 1)); printf 'FAIL %s\n' "$desc"; sed 's/^/     | /' "$CASE/stderr"; fi
}
rc_is() { [[ "$RC" == "$1" ]]; }

new_case
run_export
check "exits 0" rc_is 0
check "  ... runs the backup first" test -s "$CASE/backup.ran"
check "  ... streams exactly the fresh dump on stdout" bash -c "[[ \"\$(cat '$CASE/stdout')\" == PGDMP-NEW ]]"
check "  ... keeps log lines off stdout" bash -c "! grep -q 'backup log line' '$CASE/stdout'"
check "  ... and on stderr" grep -q 'backup log line' "$CASE/stderr"

new_case
run_export STUB_NO_NEW=1
check "streams the newest existing dump, ignoring oddly named files" bash -c "[[ \"\$(cat '$CASE/stdout')\" == PGDMP-OLD ]]"

new_case
touch "$CASE/backups/finanzas-20260101-0330.dump"
run_export
check "rate limit: a dump younger than 30 minutes is streamed as is" bash -c "[[ \"\$(cat '$CASE/stdout')\" == PGDMP-OLD ]]"
check "  ... without taking a new backup" bash -c "[[ ! -e '$CASE/backup.ran' ]]"

new_case
touch -d "20 minutes ago" "$CASE/backups/finanzas-20260101-0330.dump"
run_export FINANZAS_EXPORT_MIN_AGE_MIN=10
check "rate limit: the threshold is configurable (20 min old > 10 min limit)" test -s "$CASE/backup.ran"

new_case
run_export STUB_FAIL=1
check "fails when the backup fails" rc_is 3
check "  ... streaming nothing" bash -c "[[ ! -s '$CASE/stdout' ]]"

new_case
rm -f "$CASE"/backups/finanzas-2*.dump
run_export STUB_NO_NEW=1
check "fails when there is no dump at all" rc_is 4

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
