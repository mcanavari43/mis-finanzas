#!/usr/bin/env bash
# Tests for backup-postgres.sh: the happy path, rotation, and every failure
# that must not leave a broken or partial dump behind. docker is replaced by a
# stub on PATH, so no real container is touched. Run from anywhere:
#
#   bash deploy/vps/test-backup-postgres.sh
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/backup-postgres.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

pass=0
fail=0

# ---------- stub ----------
mkdir -p "$WORK/bin"
cat >"$WORK/bin/docker" <<'STUB'
#!/usr/bin/env bash
# Records every call. `exec <c> sh -c <pg_dump...>` prints a fake dump;
# `exec -i <c> pg_restore --list` checks stdin is the fake dump.
printf '%s\n' "$*" >>"$STUB_DIR/docker.calls"
if [[ "$1" == "exec" && "$2" == "-i" ]]; then
  body="$(cat)"
  [[ -z "${STUB_RESTORE_FAIL:-}" && "$body" == FAKE-DUMP* ]] && exit 0
  exit 1
fi
if [[ "$1" == "exec" ]]; then
  [[ -n "${STUB_DUMP_FAIL:-}" ]] && exit 1
  [[ -n "${STUB_DUMP_EMPTY:-}" ]] && exit 0
  printf 'FAKE-DUMP'
  exit 0
fi
echo "docker stub: unexpected args: $*" >&2
exit 99
STUB
chmod +x "$WORK/bin/docker"
# Git Bash has no flock: the other tests get a no-op, the contention test needs the real one.
HAVE_FLOCK=""
if command -v flock >/dev/null 2>&1; then HAVE_FLOCK=1; else
  printf '#!/usr/bin/env bash\nexit 0\n' >"$WORK/bin/flock"; chmod +x "$WORK/bin/flock"
fi
cat >"$WORK/bin/curl" <<'STUB'
#!/usr/bin/env bash
echo "$*" >>"$STUB_DIR/curl.calls"
[[ -z "${STUB_CURL_FAIL:-}" ]]
STUB
chmod +x "$WORK/bin/curl"

# ---------- helpers ----------
new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/backups" "$CASE/stub"
  : >"$CASE/stub/docker.calls"
  : >"$CASE/stub/curl.calls"
}

# run_backup <stamp> [ENV=value ...] -> sets RC and OUT
run_backup() {
  local stamp="$1"; shift
  set +e
  OUT="$(env PATH="$WORK/bin:$PATH" STUB_DIR="$CASE/stub" \
    FINANZAS_BACKUP_DIR="$CASE/backups" FINANZAS_BACKUP_STAMP="$stamp" "$@" \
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
rc_is() { [[ "$RC" == "$1" ]]; }
exists() { [[ -f "$CASE/backups/$1" ]]; }
absent() { [[ ! -e "$CASE/backups/$1" ]]; }
no_partials() { ! compgen -G "$CASE/backups/*.partial" >/dev/null; }
count_is() { [[ "$(find "$CASE/backups" -maxdepth 1 -name 'finanzas-????????-????.dump' | wc -l)" -eq "$1" ]]; }
seed() { local n; for n in "$@"; do printf 'old-%s' "$n" >"$CASE/backups/finanzas-$n.dump"; done; }

# ---------- happy path ----------
new_case
run_backup 20260101-0330
check "writes the dump under its timestamped name" exists finanzas-20260101-0330.dump
check "  ... with the pg_dump output" grep -q '^FAKE-DUMP$' "$CASE/backups/finanzas-20260101-0330.dump"
check "  ... and exits 0" rc_is 0
check "  ... leaving no partial file" no_partials
check "  ... dumping from the production database container" grep -q 'exec mis-finanzas-prod-db sh -c' "$CASE/stub/docker.calls"
check "  ... without a password on any command line" bash -c "! grep -qi password '$CASE/stub/docker.calls'"
check "  ... and verifying the dump with pg_restore" grep -q 'exec -i mis-finanzas-prod-db pg_restore --list' "$CASE/stub/docker.calls"

# ---------- concurrent runs serialize ----------
if [[ -n "$HAVE_FLOCK" ]]; then
  new_case
  ( exec 8>"$CASE/backups/.lock"; flock 8; sleep 6 ) &
  holder=$!
  sleep 1
  run_backup 20260101-0330 FINANZAS_BACKUP_LOCK_WAIT=1
  check "fails (exit 5) when another backup holds the lock past the wait" rc_is 5
  check "  ... without running pg_dump or leaving a partial" bash -c "[[ ! -s '$CASE/stub/docker.calls' ]] && ! compgen -G '$CASE/backups/*.partial' >/dev/null"
  kill "$holder" 2>/dev/null || true
  wait "$holder" 2>/dev/null || true

  new_case
  ( exec 8>"$CASE/backups/.lock"; flock 8; sleep 2 ) &
  holder=$!
  sleep 1
  run_backup 20260101-0330 FINANZAS_BACKUP_LOCK_WAIT=30
  check "waits for the other backup and then succeeds" rc_is 0
  check "  ... writing its dump" exists finanzas-20260101-0330.dump
  wait "$holder" 2>/dev/null || true
else
  printf 'skip lock-contention tests (no flock on this platform; CI runs them)\n'
fi

new_case
run_backup 20260101-0330 FINANZAS_BACKUP_LOCK_WAIT=abc
check "rejects a non-numeric lock wait" rc_is 2

# ---------- rotation ----------
new_case
seed 20260101-0330 20260102-0330 20260103-0330 20260104-0330 20260105-0330
: >"$CASE/backups/notes.txt"
: >"$CASE/backups/finanzas-manual-keep-me.dump"
run_backup 20260106-0330 FINANZAS_BACKUP_KEEP=3
check "keeps only the newest 3 dumps" count_is 3
check "  ... the new one" exists finanzas-20260106-0330.dump
check "  ... and the two before it" exists finanzas-20260105-0330.dump
check "  ... dropping the oldest" absent finanzas-20260101-0330.dump
check "  ... without touching other files" exists notes.txt
check "  ... or dumps that do not follow the naming scheme" exists finanzas-manual-keep-me.dump

new_case
seed 20260101-0330 20260102-0330
run_backup 20260103-0330
check "keeps everything while under the default limit of 14" count_is 3

new_case
for day in 01 02 03 04 05 06 07 08 09 10 11 12 13 14 15; do seed "202601$day-0330"; done
run_backup 20260116-0330
check "default retention is 14 dumps" count_is 14
check "  ... oldest ones are gone" absent finanzas-20260101-0330.dump
check "  ... including the second oldest" absent finanzas-20260102-0330.dump
check "  ... and the 14th newest is still there" exists finanzas-20260103-0330.dump

# ---------- failures never leave a broken dump, and never rotate good ones away ----------
new_case
seed 20260101-0330 20260102-0330
run_backup 20260103-0330 STUB_DUMP_FAIL=1 FINANZAS_BACKUP_KEEP=2
check "a failing pg_dump exits 3" rc_is 3
check "  ... writes no dump" absent finanzas-20260103-0330.dump
check "  ... leaves no partial file" no_partials
check "  ... and rotates nothing away" count_is 2

new_case
seed 20260101-0330
run_backup 20260102-0330 STUB_DUMP_EMPTY=1
check "an empty dump exits 3" rc_is 3
check "  ... is not kept" absent finanzas-20260102-0330.dump
check "  ... and leaves no partial file" no_partials

new_case
seed 20260101-0330 20260102-0330
run_backup 20260103-0330 STUB_RESTORE_FAIL=1 FINANZAS_BACKUP_KEEP=2
check "a dump pg_restore cannot read exits 4" rc_is 4
check "  ... is not kept" absent finanzas-20260103-0330.dump
check "  ... leaves no partial file" no_partials
check "  ... and keeps the earlier good dumps" count_is 2

# ---------- dead-man's switch ----------
new_case
run_backup 20260101-0330
check "no ping when BACKUP_PING_URL is unset" bash -c "[[ ! -s '$CASE/stub/curl.calls' ]]"

new_case
run_backup 20260101-0330 BACKUP_PING_URL=https://ping.example.org/abc
check "a successful backup pings the URL once" bash -c "[[ \$(wc -l <'$CASE/stub/curl.calls') -eq 1 ]]"
check "  ... with fail-fast, silent and a 10 second limit" grep -q -- '-fsS --max-time 10 https://ping.example.org/abc' "$CASE/stub/curl.calls"

new_case
run_backup 20260101-0330 BACKUP_PING_URL=https://ping.example.org/abc STUB_CURL_FAIL=1
check "a failing ping does not fail the backup" rc_is 0
check "  ... and the dump is kept" exists finanzas-20260101-0330.dump

for failing in STUB_DUMP_FAIL STUB_DUMP_EMPTY STUB_RESTORE_FAIL; do
  new_case
  run_backup 20260101-0330 BACKUP_PING_URL=https://ping.example.org/abc "$failing=1"
  check "no ping when the backup fails ($failing)" bash -c "[[ ! -s '$CASE/stub/curl.calls' ]]"
done

new_case
run_backup 20260101-0330 BACKUP_PING_URL="file:///etc/passwd"
check "a non-http ping URL is rejected" rc_is 2

# ---------- stale partial files ----------
new_case
touch -d '3 days ago' "$CASE/backups/finanzas-20251228-0330.dump.partial"
touch -d '2 hours ago' "$CASE/backups/finanzas-20260101-0100.dump.partial"
touch -d '3 days ago' "$CASE/backups/notes.txt"
seed 20251231-0330
run_backup 20260101-0330
check "a partial file older than a day is deleted" absent finanzas-20251228-0330.dump.partial
check "  ... a recent one (possibly a running backup) is kept" exists finanzas-20260101-0100.dump.partial
check "  ... other old files are untouched" exists notes.txt
check "  ... and real dumps are untouched" exists finanzas-20251231-0330.dump

# ---------- bad settings ----------
for bad in 0 -1 abc "3 4"; do
  new_case
  run_backup 20260101-0330 FINANZAS_BACKUP_KEEP="$bad"
  check "rejects FINANZAS_BACKUP_KEEP='$bad'" rc_is 2
  check "  ... without calling docker" bash -c "[[ ! -s '$CASE/stub/docker.calls' ]]"
done

new_case
run_backup "../../etc/x"
check "rejects a malformed timestamp" rc_is 2

# File modes mean nothing on Git Bash for Windows (NTFS); check them on real POSIX systems.
case "$(uname -s)" in
  MINGW* | MSYS* | CYGWIN*) ;;
  *)
    new_case
    run_backup 20260101-0330
    mode="$(stat -c %a "$CASE/backups/finanzas-20260101-0330.dump" 2>/dev/null || stat -f %Lp "$CASE/backups/finanzas-20260101-0330.dump")"
    check "dumps are readable by the owner only (mode $mode)" test "$mode" = 600
    ;;
esac

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
