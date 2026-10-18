#!/usr/bin/env bash
# Tests for finanzas-backup-suspend.sh (the suspend decision) and the system-sleep
# hook. systemctl and loginctl are stubs that assert their arguments. Time is fixed
# through FINANZAS_SUSPEND_NOW. Run from anywhere:
#
#   bash deploy/notebook/test-finanzas-backup-suspend.sh
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$DIR/finanzas-backup-suspend.sh"
HOOK="$DIR/finanzas-backup-sleep-hook.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
pass=0
fail=0

# Scenario clock (epoch seconds). The machine resumes at T0; the service starts at T0+10.
T0=1700000000
START=$((T0 + 10))

mkdir -p "$WORK/bin"
# systemctl: `show --timestamp=unix -p LastTriggerUSec --value <timer>` and `suspend` only.
cat >"$WORK/bin/systemctl" <<'STUB'
#!/usr/bin/env bash
if [[ "$*" == "show --timestamp=unix -p LastTriggerUSec --value finanzas-backup.timer" ]]; then
  [[ -z "${STUB_SYSTEMCTL_FAIL:-}" ]] || exit 1
  echo "${STUB_TRIGGER:-n/a}"
  exit 0
fi
if [[ "$*" == "suspend" ]]; then echo suspended >>"$STUB_DIR/suspend.calls"; exit 0; fi
echo "systemctl stub: unexpected args: $*" >&2; exit 99
STUB
# loginctl: STUB_SESSIONS = "id:Class:Active:LockedHint:IdleHint:IdleSinceHintUsec ..."
cat >"$WORK/bin/loginctl" <<'STUB'
#!/usr/bin/env bash
[[ -z "${STUB_LOGINCTL_FAIL:-}" ]] || exit 1
if [[ "$*" == "list-sessions --no-legend" ]]; then
  for s in ${STUB_SESSIONS:-}; do echo "${s%%:*} 1000 user seat0"; done
  exit 0
fi
if [[ "$1" == "show-session" && "${*:3}" == "-p Class -p Active -p LockedHint -p IdleHint -p IdleSinceHint" && $# -eq 12 ]]; then
  for s in ${STUB_SESSIONS:-}; do
    if [[ "${s%%:*}" == "$2" ]]; then
      IFS=: read -r _ c a l i t <<<"$s"
      echo "Class=$c"; echo "Active=$a"; echo "LockedHint=$l"; echo "IdleHint=$i"; echo "IdleSinceHint=$t"
    fi
  done
  exit 0
fi
echo "loginctl stub: unexpected args: $*" >&2; exit 99
STUB
chmod +x "$WORK"/bin/*

new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/stub"
  printf '%s' "$T0" >"$CASE/resume"
}

# run_helper <start|stop> <now> [ENV=value ...] -> sets RC and OUT
run_helper() {
  local mode="$1" now="$2"; shift 2
  set +e
  OUT="$(env PATH="$WORK/bin:$PATH" STUB_DIR="$CASE/stub" FINANZAS_SUSPEND_STATE="$CASE/state" \
    FINANZAS_SUSPEND_RESUME_STAMP="$CASE/resume" FINANZAS_SUSPEND_NOW="$now" "$@" \
    bash "$SCRIPT" "$mode" 2>&1)"
  RC=$?
  set -e
}

# run_cycle [ENV=value ...]: a timer run (start at T0+10, stop at T0+400) unless STUB_TRIGGER says otherwise.
run_cycle() {
  run_helper start "$START" "$@"
  run_helper stop "$((T0 + 400))" "$@"
}

check() {
  local desc="$1"; shift
  if "$@"; then pass=$((pass + 1)); printf 'ok   %s\n' "$desc"
  else fail=$((fail + 1)); printf 'FAIL %s\n' "$desc"; printf '%s\n' "$OUT" | sed 's/^/     | /'; fi
}
rc_is() { [[ "$RC" == "$1" ]]; }
suspended() { [[ -s "$CASE/stub/suspend.calls" ]]; }
not_suspended() { [[ ! -s "$CASE/stub/suspend.calls" ]]; }

TIMER_TRIGGER="@$((START - 1))"
USEC_BEFORE=$(((T0 - 3600) * 1000000))   # idle since an hour before the wake
USEC_AFTER=$(((T0 + 60) * 1000000))      # input one minute after the wake

# ---------- should suspend ----------
new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS=""
check "timer wake-up and nobody logged in: suspends" suspended
check "  ... exits 0" rc_is 0
check "  ... removing its state file" test ! -e "$CASE/state"

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:yes:yes:yes:$USEC_BEFORE"
check "timer wake-up, session locked and idle since before the wake: suspends" suspended

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:no:no:no:0 c2:greeter:yes:no:no:0 c3:manager:yes:no:no:0"
check "inactive, greeter and manager sessions do not block" suspended

# ---------- must NOT suspend ----------
new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:yes:yes:yes:$USEC_AFTER"
check "lid opened after the wake (input after resume): does NOT suspend" not_suspended
check "  ... says why" grep -q 'activity since the wake-up' <<<"$OUT"

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:yes:yes:no:$USEC_BEFORE"
check "session locked but not idle (owner typing the password): does NOT suspend" not_suspended

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:yes:no:yes:$USEC_BEFORE"
check "unlocked session: does NOT suspend" not_suspended

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:yes:yes:yes:$USEC_BEFORE c2:user:yes:no:no:0"
check "one quiet session and one in use: does NOT suspend" not_suspended

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS="c1:user:yes:yes:yes:"
check "unknown idle time: does NOT suspend" not_suspended

new_case
run_cycle STUB_TRIGGER="@$((START - 100000))" STUB_SESSIONS=""
check "manual start (the timer did not trigger this run): does NOT suspend" not_suspended

new_case
run_cycle STUB_TRIGGER="n/a" STUB_SESSIONS=""
check "timer never triggered: does NOT suspend" not_suspended

new_case
rm -f "$CASE/resume"
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS=""
check "missing resume stamp: does NOT suspend" not_suspended

new_case
printf 'garbage' >"$CASE/resume"
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS=""
check "corrupt resume stamp: does NOT suspend" not_suspended

new_case
printf '%s' "$((T0 - 100000))" >"$CASE/resume"
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS=""
check "resume stamp long before the run (Persistent catch-up, not a wake): does NOT suspend" not_suspended

new_case
printf '%s' "$((START + 50))" >"$CASE/resume"
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_SESSIONS=""
check "resume stamp after the service start: does NOT suspend" not_suspended

new_case
run_cycle STUB_TRIGGER="$TIMER_TRIGGER" STUB_LOGINCTL_FAIL=1
check "loginctl failing: does NOT suspend" not_suspended

new_case
run_cycle STUB_SYSTEMCTL_FAIL=1 STUB_SESSIONS=""
check "systemctl show failing: does NOT suspend" not_suspended
check "  ... without failing the service" rc_is 0

new_case
run_helper stop "$((T0 + 400))" STUB_SESSIONS=""
check "stop without a start record: does NOT suspend" not_suspended

new_case
run_helper start "$START" STUB_TRIGGER="$TIMER_TRIGGER"
check "start succeeds and writes the run state" test -s "$CASE/state"

new_case
run_helper explode "$START"
check "rejects an unknown mode" rc_is 2

# ---------- the system-sleep hook ----------
new_case
set +e
OUT="$(env FINANZAS_SUSPEND_RESUME_STAMP="$CASE/resume" bash "$HOOK" pre suspend 2>&1)"; RC=$?
set -e
check "hook: 'pre' does not touch the stamp" bash -c "[[ \"\$(cat '$CASE/resume')\" == '$T0' ]]"
set +e
OUT="$(env FINANZAS_SUSPEND_RESUME_STAMP="$CASE/resume" bash "$HOOK" post suspend 2>&1)"; RC=$?
set -e
check "hook: 'post' writes the current epoch" bash -c "[[ \"\$(cat '$CASE/resume')\" =~ ^[0-9]+\$ && \"\$(cat '$CASE/resume')\" -gt $T0 ]]"
check "  ... and exits 0" rc_is 0

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))
