#!/usr/bin/env bash
# Puts the notebook back to sleep after the nightly backup pull, but ONLY when that
# is certain to be safe. Runs as root from the service, never through sudo:
#
#   ExecStartPre=+/usr/local/bin/finanzas-backup-suspend start
#   ExecStopPost=+/usr/local/bin/finanzas-backup-suspend stop
#
# ("+" runs the command with full privileges outside the service sandbox, so the
# unprivileged, sandboxed backup process needs no sudo rule to suspend.)
#
# start: records when the service started and whether the TIMER started it (the
#        timer's LastTriggerUSec is within TRIGGER_SLACK seconds; a manual
#        `systemctl start` does not move it). Never fails the service.
# stop:  suspends only if ALL hold, otherwise the machine stays awake:
#   1. the timer started this run (not a manual start);
#   2. the resume stamp (written by the system-sleep hook on every resume) exists
#      and is at most WINDOW seconds before the service start;
#   3. every logind session of a real user (Class=user) is either not Active, or
#      is locked (LockedHint=yes) AND idle (IdleHint=yes) AND has been idle since
#      BEFORE the resume stamp. Any input after the wake (the owner opened the lid
#      and is typing the password) makes IdleSinceHint newer or IdleHint no.
#   Any missing, unparsable or failing check counts as "not safe".
set -euo pipefail
umask 077

# Overridable for tests only (this runs as root from a unit; the environment is fixed).
readonly STATE_FILE="${FINANZAS_SUSPEND_STATE:-/run/finanzas-backup-state}"
readonly RESUME_STAMP="${FINANZAS_SUSPEND_RESUME_STAMP:-/run/finanzas-backup-resume}"
readonly TIMER_UNIT="${FINANZAS_SUSPEND_TIMER_UNIT:-finanzas-backup.timer}"
readonly WINDOW="${FINANZAS_SUSPEND_WINDOW:-300}"
readonly TRIGGER_SLACK="${FINANZAS_SUSPEND_TRIGGER_SLACK:-120}"

log() { printf '%s %s\n' "$(date +%Y-%m-%dT%H:%M:%S%z)" "$*"; }
now() { printf '%s' "${FINANZAS_SUSPEND_NOW:-$(date +%s)}"; }

cmd_start() {
  local started trigger timer=0
  started="$(now)"
  trigger="$(systemctl show --timestamp=unix -p LastTriggerUSec --value "$TIMER_UNIT" 2>/dev/null)" || trigger=""
  if [[ "$trigger" =~ ^@([0-9]+)$ ]]; then
    local age=$((started - BASH_REMATCH[1]))
    if ((age >= -5 && age <= TRIGGER_SLACK)); then timer=1; fi
  fi
  printf 'START=%s\nTIMER=%s\n' "$started" "$timer" >"$STATE_FILE.tmp"
  mv -f -- "$STATE_FILE.tmp" "$STATE_FILE"
  log "suspend-helper: run started, timer_triggered=$timer"
}

# Echoes why it is not safe and returns 1, or returns 0 when every session is quiet.
sessions_are_quiet() {
  local resume_usec="$1" list id props class active locked idle since
  list="$(loginctl list-sessions --no-legend 2>/dev/null)" || { echo "cannot list sessions"; return 1; }
  while read -r id _; do
    [[ -n "$id" ]] || continue
    props="$(loginctl show-session "$id" -p Class -p Active -p LockedHint -p IdleHint -p IdleSinceHint 2>/dev/null)" \
      || { echo "cannot inspect session $id"; return 1; }
    class="$(sed -n 's/^Class=//p' <<<"$props")"
    active="$(sed -n 's/^Active=//p' <<<"$props")"
    locked="$(sed -n 's/^LockedHint=//p' <<<"$props")"
    idle="$(sed -n 's/^IdleHint=//p' <<<"$props")"
    since="$(sed -n 's/^IdleSinceHint=//p' <<<"$props")"
    [[ -n "$class" && -n "$active" ]] || { echo "session $id: unknown state"; return 1; }
    [[ "$class" == "user" ]] || continue
    [[ "$active" == "yes" ]] || continue
    if [[ "$locked" != "yes" ]]; then echo "session $id is active and not locked"; return 1; fi
    if [[ "$idle" != "yes" ]]; then echo "session $id is not idle"; return 1; fi
    if [[ ! "$since" =~ ^[0-9]+$ ]] || ((since == 0 || since >= resume_usec)); then
      echo "session $id had activity since the wake-up (or no idle time is known)"; return 1
    fi
  done <<<"$list"
}

cmd_stop() {
  local start="" timer="" line stamp why
  trap 'rm -f -- "$STATE_FILE"' EXIT
  if [[ -r "$STATE_FILE" ]]; then
    while IFS= read -r line; do
      case "$line" in
        START=*) start="${line#START=}" ;;
        TIMER=*) timer="${line#TIMER=}" ;;
      esac
    done <"$STATE_FILE"
  fi
  [[ "$start" =~ ^[0-9]+$ && "$timer" == "1" ]] || { log "suspend-helper: staying awake (not started by the timer, or no run state)"; return 0; }

  stamp=""
  if [[ -r "$RESUME_STAMP" ]]; then stamp="$(<"$RESUME_STAMP")"; fi
  [[ "$stamp" =~ ^[0-9]+$ ]] || { log "suspend-helper: staying awake (no resume stamp)"; return 0; }
  if ((start < stamp || start - stamp > WINDOW)); then
    log "suspend-helper: staying awake (service did not start within ${WINDOW}s after a resume)"; return 0
  fi

  if ! why="$(sessions_are_quiet "$((stamp * 1000000))")"; then
    log "suspend-helper: staying awake ($why)"; return 0
  fi
  log "suspend-helper: suspending (timer wake-up, nobody has touched the machine since)"
  systemctl suspend || log "WARNING: systemctl suspend failed"
}

case "${1:-}" in
  start) cmd_start || true ;;
  stop) cmd_stop ;;
  *) echo "usage: $0 start|stop" >&2; exit 2 ;;
esac
