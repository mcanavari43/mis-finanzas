#!/usr/bin/env bash
# Tests for finanzas-backup.sh: pull, validation, rotation and retries. ssh, the
# reachability probe and pg_restore are stubs that ASSERT the arguments they get
# (a stub that answers whatever it is asked would hide a broken command line), so
# nothing real is contacted. Run from anywhere:
#
#   bash deploy/notebook/test-finanzas-backup.sh
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/finanzas-backup.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
pass=0
fail=0

mkdir -p "$WORK/bin"
# ssh: fails (exit 99) unless called with exactly the expected options.
# STUB_SSH_FAILS=<n> fails the first n valid calls; STUB_SSH_BODY picks the payload.
cat >"$WORK/bin/ssh" <<'STUB'
#!/usr/bin/env bash
args=" $* "
for want in " -F /dev/null " " -T " " -p 22 " " -i $STUB_KEY " " -o IdentitiesOnly=yes " " -o BatchMode=yes " \
    " -o StrictHostKeyChecking=yes " " -o UserKnownHostsFile=$STUB_KNOWN_HOSTS " " -o GlobalKnownHostsFile=/dev/null " \
    " -o ConnectTimeout=10 " " ${STUB_USER:-administrator}@vps.example.org "; do
  [[ "$args" == *"$want"* ]] || { echo "ssh stub: missing option:$want" >&2; exit 99; }
done
# The last argument must be the destination: no remote command may be sent.
[[ "${*: -1}" == "${STUB_USER:-administrator}@vps.example.org" ]] || { echo "ssh stub: unexpected trailing args" >&2; exit 99; }
printf '%s\n' "$*" >>"$STUB_DIR/ssh.calls"
calls="$(wc -l <"$STUB_DIR/ssh.calls")"
((calls > ${STUB_SSH_FAILS:-0})) || { echo "Connection refused" >&2; exit 255; }
case "${STUB_SSH_BODY:-ok}" in
  ok) printf 'PGDMP-fake-dump-content' ;;
  empty) ;;
  invalid) printf '<html>not a dump</html>' ;;
esac
STUB
# pg_restore: only `-l <file>` is accepted; fails when STUB_PGRESTORE_FAIL is set.
cat >"$WORK/bin/pg_restore" <<'STUB'
#!/usr/bin/env bash
[[ $# -eq 2 && "$1" == "-l" && -s "$2" ]] || { echo "pg_restore stub: bad args: $*" >&2; exit 99; }
echo called >>"$STUB_DIR/pg_restore.calls"
[[ -z "${STUB_PGRESTORE_FAIL:-}" ]]
STUB
cat >"$WORK/probe.sh" <<'STUB'
#!/usr/bin/env bash
[[ $# -eq 2 && "$1" == "vps.example.org" && "$2" == "22" ]] || { echo "probe stub: bad args: $*" >&2; exit 99; }
[[ -z "${STUB_VPS_DOWN:-}" ]]
STUB
if ! command -v flock >/dev/null 2>&1; then printf '#!/usr/bin/env bash\nexit 0\n' >"$WORK/bin/flock"; fi
chmod +x "$WORK"/bin/* "$WORK/probe.sh"
: >"$WORK/key"
: >"$WORK/known_hosts"

new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/dest" "$CASE/stub"
  : >"$CASE/stub/ssh.calls"
}

# run_backup [ENV=value ...] -> sets RC and OUT
run_backup() {
  set +e
  OUT="$(env PATH="$WORK/bin:$PATH" STUB_DIR="$CASE/stub" STUB_KEY="$WORK/key" STUB_KNOWN_HOSTS="$WORK/known_hosts" HOME="$CASE" \
    FINANZAS_BACKUP_HOST=vps.example.org FINANZAS_BACKUP_KEY="$WORK/key" FINANZAS_BACKUP_KNOWN_HOSTS="$WORK/known_hosts" \
    FINANZAS_BACKUP_DEST="$CASE/dest" FINANZAS_BACKUP_LOCK="$CASE/lock" FINANZAS_BACKUP_PROBE_CMD="$WORK/probe.sh" \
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
mode_is() { [[ "$(uname -s)" != Linux ]] || [[ "$(stat -c %a "$1")" == "$2" ]]; }

# ---------- pull ----------
new_case
run_backup
check "pulls a dump and exits 0 (ssh stub accepted every expected option)" rc_is 0
check "  ... stored under a timestamped name" dump_count 1
check "  ... with the pulled content" grep -q 'PGDMP-fake-dump-content' "$CASE"/dest/finanzas-*.dump
check "  ... as a private file" mode_is "$(printf '%s' "$CASE"/dest/finanzas-*.dump)" 600
check "  ... leaving no partial file" bash -c "! compgen -G '$CASE/dest/*.partial' >/dev/null"
check "  ... never logging the dump" bash -c "! grep -q 'fake-dump' <<<\"\$1\"" _ "$OUT"
check "  ... validating with pg_restore -l when it is installed" test -s "$CASE/stub/pg_restore.calls"

new_case
run_backup FINANZAS_BACKUP_USER=backup_user STUB_USER=backup_user
check "pulls as the configured remote user" rc_is 0

new_case
run_backup FINANZAS_BACKUP_PG_RESTORE=definitely-not-installed
check "works without a local pg_restore (PGDMP check only)" rc_is 0
check "  ... not calling pg_restore" bash -c "[[ ! -e '$CASE/stub/pg_restore.calls' ]]"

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
run_backup STUB_PGRESTORE_FAIL=1 FINANZAS_BACKUP_ATTEMPTS=1
check "rejects a dump that pg_restore -l cannot read" rc_is 1
check "  ... keeping nothing" dump_count 0

new_case
run_backup FINANZAS_BACKUP_HOST=
check "refuses to run without a host" rc_is 2

new_case
run_backup 'FINANZAS_BACKUP_USER=bad user;id'
check "refuses an invalid remote user" rc_is 2
check "  ... without calling ssh" ssh_calls 0

new_case
run_backup FINANZAS_BACKUP_KNOWN_HOSTS="$CASE/missing"
check "refuses to run without a known_hosts file" rc_is 2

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

# A dump stamped far in the future (wrong clock) must neither count nor be deleted.
new_case
for d in 01 02 03; do printf 'old' >"$CASE/dest/finanzas-202601$d-0400.dump"; done
printf 'future' >"$CASE/dest/finanzas-20990101-0400.dump"
run_backup FINANZAS_BACKUP_KEEP=2
check "ignores dumps stamped in the far future when rotating" test -e "$CASE/dest/finanzas-20990101-0400.dump"
check "  ... still rotating the real ones (2 + the future one)" dump_count 3
check "  ... dropping the oldest real dump" test ! -e "$CASE/dest/finanzas-20260101-0400.dump"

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

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
