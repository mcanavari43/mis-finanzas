#!/usr/bin/env bash
# Tests for finanzas-backup.sh: pull, validation, rotation, retries and the
# suspend decision. ssh, journalctl, loginctl, the reachability probe and the
# suspend command are stubs, so nothing real is contacted or suspended.
#
#   bash deploy/notebook/test-finanzas-backup.sh
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/finanzas-backup.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
pass=0
fail=0
NOW_HOUR="$(date +%H)"

mkdir -p "$WORK/bin"
# ssh: STUB_SSH_FAILS=<n> fails the first n calls; STUB_SSH_BODY picks the payload.
cat >"$WORK/bin/ssh" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$STUB_DIR/ssh.calls"
calls="$(wc -l <"$STUB_DIR/ssh.calls")"
((calls > ${STUB_SSH_FAILS:-0})) || { echo "Connection refused" >&2; exit 255; }
case "${STUB_SSH_BODY:-ok}" in
  ok) printf 'PGDMP-fake-dump-content' ;;
  empty) ;;
  invalid) printf '<html>not a dump</html>' ;;
esac
STUB
# journalctl: prints the systemd-sleep resume line only when STUB_RESUMED is set.
cat >"$WORK/bin/journalctl" <<'STUB'
#!/usr/bin/env bash
[[ -z "${STUB_RESUMED:-}" ]] || echo "System returned from sleep operation 'suspend'."
STUB
# loginctl: STUB_SESSIONS="<id>:<Active>:<LockedHint> ..." ; STUB_LOGINCTL_FAIL breaks it.
cat >"$WORK/bin/loginctl" <<'STUB'
#!/usr/bin/env bash
[[ -z "${STUB_LOGINCTL_FAIL:-}" ]] || exit 1
if [[ "$1" == "list-sessions" ]]; then
  for s in ${STUB_SESSIONS:-}; do echo "${s%%:*} 1000 user seat0"; done
  exit 0
fi
if [[ "$1" == "show-session" ]]; then
  for s in ${STUB_SESSIONS:-}; do
    if [[ "${s%%:*}" == "$2" ]]; then IFS=: read -r _ a l <<<"$s"; echo "Active=$a"; echo "LockedHint=$l"; fi
  done
fi
STUB
cat >"$WORK/probe.sh" <<'STUB'
#!/usr/bin/env bash
[[ -z "${STUB_VPS_DOWN:-}" ]]
STUB
cat >"$WORK/suspend.sh" <<'STUB'
#!/usr/bin/env bash
echo suspended >>"$STUB_DIR/suspend.calls"
STUB
if ! command -v flock >/dev/null 2>&1; then printf "#!/usr/bin/env bash
exit 0
" >"$WORK/bin/flock"; fi
chmod +x "$WORK"/bin/* "$WORK/probe.sh" "$WORK/suspend.sh"
: >"$WORK/key"

new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/dest" "$CASE/stub"
  : >"$CASE/stub/ssh.calls"
}

# run_backup [ENV=value ...] -> sets RC and OUT
run_backup() {
  set +e
  OUT="$(env PATH="$WORK/bin:$PATH" STUB_DIR="$CASE/stub" HOME="$CASE" \
    FINANZAS_BACKUP_HOST=vps.example.org FINANZAS_BACKUP_KEY="$WORK/key" FINANZAS_BACKUP_DEST="$CASE/dest" \
    FINANZAS_BACKUP_LOCK="$CASE/lock" FINANZAS_BACKUP_PROBE_CMD="$WORK/probe.sh" \
    FINANZAS_BACKUP_SUSPEND_CMD="$WORK/suspend.sh" FINANZAS_BACKUP_WAKE_HOURS="$NOW_HOUR" \
    FINANZAS_BACKUP_RETRY_DELAY=0 FINANZAS_BACKUP_NET_WAIT=1 FINANZAS_BACKUP_NET_INTERVAL=1 "$@" \
    bash "$SCRIPT" 2>&1)"
  RC=$?
  set -e
}
check() {
  local desc="$1"; shift
  if "$@"; then pass=$((pass + 1)); printf 'ok   %s\n' "$desc"
  else fail=$((fail + 1)); printf 'FAIL %s\n' "$desc"; printf '%s\n' "$OUT" | sed 's/^/     | /'; fi
}
rc_is() { [[ "$RC" == "$1" ]]; }
dump_count() { [[ "$(find "$CASE/dest" -maxdepth 1 -name 'finanzas-????????-????.dump' | wc -l)" -eq "$1" ]]; }
ssh_calls() { [[ "$(wc -l <"$CASE/stub/ssh.calls")" -eq "$1" ]]; }
suspended() { [[ -s "$CASE/stub/suspend.calls" ]]; }
not_suspended() { [[ ! -s "$CASE/stub/suspend.calls" ]]; }
mode_is() { [[ "$(uname -s)" != Linux ]] || [[ "$(stat -c %a "$1")" == "$2" ]]; }

# ---------- pull ----------
new_case
run_backup
check "pulls a dump and exits 0" rc_is 0
check "  ... stored under a timestamped name" dump_count 1
check "  ... with the pulled content" grep -q 'PGDMP-fake-dump-content' "$CASE"/dest/finanzas-*.dump
check "  ... as a private file" mode_is "$(printf '%s' "$CASE"/dest/finanzas-*.dump)" 600
check "  ... leaving no partial file" bash -c "! compgen -G '$CASE/dest/*.partial' >/dev/null"
check "  ... using the dedicated key, BatchMode and strict host keys" grep -q -e "-i $WORK/key .*BatchMode=yes .*StrictHostKeyChecking=yes" "$CASE/stub/ssh.calls"
check "  ... connecting as administrator to the configured host" grep -q 'administrator@vps.example.org' "$CASE/stub/ssh.calls"
check "  ... never logging the dump" bash -c "! grep -q 'fake-dump' <<<\"\$1\"" _ "$OUT"

# ---------- validation ----------
new_case
run_backup STUB_SSH_BODY=empty FINANZAS_BACKUP_ATTEMPTS=1
check "rejects an empty dump" rc_is 1
check "  ... keeping nothing" dump_count 0

new_case
run_backup STUB_SSH_BODY=invalid FINANZAS_BACKUP_ATTEMPTS=1
check "rejects a file without the PGDMP header" rc_is 1
check "  ... keeping nothing (not even a partial)" bash -c "[[ -z \"\$(ls -A '$CASE/dest')\" ]]"

new_case
run_backup FINANZAS_BACKUP_HOST=
check "refuses to run without a host" rc_is 2

# ---------- rotation ----------
new_case
for d in 01 02 03 04 05; do printf 'old' >"$CASE/dest/finanzas-202601$d-0400.dump"; done
printf 'keep' >"$CASE/dest/notes.txt"
run_backup FINANZAS_BACKUP_KEEP=3
check "keeps only the newest 3 dumps" dump_count 3
check "  ... the new one is among them" bash -c "ls '$CASE'/dest | grep -q \"finanzas-$(date +%Y%m%d)-\""
check "  ... dropping the oldest" test ! -e "$CASE/dest/finanzas-20260101-0400.dump"
check "  ... without touching other files" test -e "$CASE/dest/notes.txt"

new_case
for d in $(seq -w 1 14); do printf 'old' >"$CASE/dest/finanzas-202601$d-0400.dump"; done
run_backup
check "default retention is 14" dump_count 14

# ---------- retries ----------
new_case
run_backup STUB_SSH_FAILS=2
check "succeeds on the 3rd attempt after two failures" rc_is 0
check "  ... after exactly 3 ssh calls" ssh_calls 3

new_case
run_backup STUB_SSH_FAILS=99
check "gives up after 3 attempts" rc_is 1
check "  ... with exactly 3 ssh calls" ssh_calls 3
check "  ... storing nothing" dump_count 0
check "  ... logging that it gave up for today" grep -q 'giving up for today' <<<"$OUT"

new_case
run_backup STUB_VPS_DOWN=1
check "does not pull while the VPS is unreachable" rc_is 1
check "  ... never calling ssh" ssh_calls 0

# ---------- suspend decision ----------
new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS=""
check "suspends after a timer wake-up with no sessions" suspended

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="c1:yes:yes"
check "suspends when the only active session is locked" suspended

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="c1:no:no"
check "suspends when the only session is inactive" suspended

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="c1:yes:no"
check "does NOT suspend with an active, unlocked session" not_suspended

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="c1:yes:yes c2:yes:no"
check "does NOT suspend if any session is in use" not_suspended

new_case
run_backup STUB_SESSIONS=""
check "does NOT suspend when the run did not follow a resume" not_suspended

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="" FINANZAS_BACKUP_WAKE_HOURS=99
check "does NOT suspend outside the allowed wake hours" not_suspended

new_case
run_backup STUB_RESUMED=1 STUB_LOGINCTL_FAIL=1
check "does NOT suspend when sessions cannot be checked" not_suspended

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="" STUB_SSH_FAILS=99
check "suspends again even after giving up (nobody is using it)" suspended
check "  ... still reporting the failure" rc_is 1

new_case
run_backup STUB_RESUMED=1 STUB_SESSIONS="c1:yes:no" STUB_SSH_FAILS=99
check "does NOT suspend after giving up if someone is using it" not_suspended

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
