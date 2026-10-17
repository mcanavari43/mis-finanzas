#!/usr/bin/env bash
# Daily PULL of a fresh PostgreSQL dump from the VPS onto the owner's notebook.
#
# Installed root-owned at /usr/local/bin/finanzas-backup.sh and run by the SYSTEM
# service finanzas-backup.service as user `administrator` (deploy/README.md, 14.6).
# The VPS never connects to the notebook: this script connects out, the VPS key is
# bound to export-latest-backup.sh, which takes a fresh backup and streams it.
#
# Per run: wait (bounded) until the VPS answers on its SSH port, pull the dump into
# a temp file (umask 077), reject it if empty or not a pg_dump custom archive
# (magic header "PGDMP"), rename it atomically to finanzas-YYYYMMDD-HHMM.dump and
# keep the newest KEEP. Up to ATTEMPTS tries spaced RETRY_DELAY seconds apart, then
# it gives up for the day (non-zero exit) instead of looping while the laptop is on.
#
# Suspend: the notebook normally sleeps and the timer wakes it (WakeSystem=true).
# After the run, success or not, it suspends the machine again ONLY when all hold:
#   - the run started within RESUME_WINDOW_MIN minutes of a resume from sleep,
#   - it started in an allowed wake hour (04 or 05 local),
#   - no logind session is active and unlocked (nobody is using the machine).
# If any check fails or cannot be answered, it does NOT suspend.
#
# Nothing but short status lines is logged; the dump is never printed.
set -euo pipefail
umask 077

# Configuration comes from /etc/default/finanzas-backup (EnvironmentFile of the service).
# FINANZAS_BACKUP_HOST is required. The other values are overridable for tests.
readonly HOST="${FINANZAS_BACKUP_HOST:-}"
readonly REMOTE_USER="${FINANZAS_BACKUP_USER:-administrator}"
readonly PORT="${FINANZAS_BACKUP_PORT:-22}"
readonly KEY="${FINANZAS_BACKUP_KEY:-$HOME/.ssh/finanzas_backup}"
readonly DEST="${FINANZAS_BACKUP_DEST:-$HOME/backups-finanzas}"
readonly KEEP="${FINANZAS_BACKUP_KEEP:-14}"
readonly ATTEMPTS="${FINANZAS_BACKUP_ATTEMPTS:-3}"
readonly RETRY_DELAY="${FINANZAS_BACKUP_RETRY_DELAY:-300}"
readonly NET_WAIT="${FINANZAS_BACKUP_NET_WAIT:-150}"
readonly NET_INTERVAL="${FINANZAS_BACKUP_NET_INTERVAL:-5}"
readonly PULL_TIMEOUT="${FINANZAS_BACKUP_PULL_TIMEOUT:-600}"
readonly RESUME_WINDOW_MIN="${FINANZAS_BACKUP_RESUME_WINDOW_MIN:-3}"
readonly WAKE_HOURS="${FINANZAS_BACKUP_WAKE_HOURS:-04 05}"
readonly SUSPEND_CMD="${FINANZAS_BACKUP_SUSPEND_CMD:-sudo -n /usr/bin/systemctl suspend}"
readonly LOCK_FILE="${FINANZAS_BACKUP_LOCK:-${XDG_RUNTIME_DIR:-/tmp}/finanzas-backup.lock}"

log() { printf '%s %s\n' "$(date +%Y-%m-%dT%H:%M:%S%z)" "$*"; }
die() { log "ERROR: $*"; exit "${2:-1}"; }

[[ "$KEEP" =~ ^[1-9][0-9]*$ && "$ATTEMPTS" =~ ^[1-9][0-9]*$ ]] || die "KEEP and ATTEMPTS must be positive integers" 2
[[ "$HOST" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || die "FINANZAS_BACKUP_HOST is missing or invalid (/etc/default/finanzas-backup)" 2
[[ -r "$KEY" ]] || die "ssh key $KEY is not readable" 2

# ---------- decide about suspending BEFORE doing anything slow ----------
# Facts are captured at the start: the run itself keeps the machine awake and busy.
woke_by_timer() {
  local hour
  hour="$(date +%H)"
  [[ " $WAKE_HOURS " == *" $hour "* ]] || return 1
  journalctl -q -b -o cat -t systemd-sleep --since "-${RESUME_WINDOW_MIN} min" 2>/dev/null \
    | grep -q 'System returned from sleep operation'
}

# Succeeds only if every logind session is known to be inactive or locked.
nobody_is_using_it() {
  local sessions id props active locked
  sessions="$(loginctl list-sessions --no-legend 2>/dev/null)" || return 1
  while read -r id _; do
    [[ -n "$id" ]] || continue
    props="$(loginctl show-session "$id" -p Active -p LockedHint 2>/dev/null)" || return 1
    active="$(sed -n 's/^Active=//p' <<<"$props")"
    locked="$(sed -n 's/^LockedHint=//p' <<<"$props")"
    [[ -n "$active" ]] || return 1
    if [[ "$active" == "yes" && "$locked" != "yes" ]]; then
      return 1
    fi
  done <<<"$sessions"
}

MAY_SUSPEND=0
if woke_by_timer; then MAY_SUSPEND=1; fi

maybe_suspend() {
  if ((MAY_SUSPEND != 1)); then log "not suspending: this run did not follow a timer wake-up"; return 0; fi
  if ! nobody_is_using_it; then log "not suspending: a session is active and unlocked (or could not be checked)"; return 0; fi
  log "suspending: the timer woke the machine and nobody is using it"
  # shellcheck disable=SC2086  # the command is a fixed, admin-supplied string split on purpose
  $SUSPEND_CMD || log "WARNING: the suspend command failed"
}

# ---------- pull ----------
vps_reachable() {
  if [[ -n "${FINANZAS_BACKUP_PROBE_CMD:-}" ]]; then
    "$FINANZAS_BACKUP_PROBE_CMD" "$HOST" "$PORT"
  else
    # shellcheck disable=SC2016  # $0/$1 expand in the inner shell on purpose
    timeout 5 bash -c 'exec 3<>"/dev/tcp/$0/$1"' "$HOST" "$PORT" 2>/dev/null
  fi
}

wait_for_vps() {
  local deadline=$((SECONDS + NET_WAIT))
  while ((SECONDS < deadline)); do
    if vps_reachable; then return 0; fi
    sleep "$NET_INTERVAL"
  done
  return 1
}

pull_once() {
  local partial="$1"
  # No command is sent: the key is bound to export-latest-backup.sh on the VPS.
  timeout "$PULL_TIMEOUT" ssh -T -p "$PORT" -i "$KEY" -o IdentitiesOnly=yes -o BatchMode=yes \
    -o StrictHostKeyChecking=yes -o ConnectTimeout=10 -o ServerAliveInterval=15 -o ServerAliveCountMax=3 \
    "$REMOTE_USER@$HOST" >"$partial" </dev/null
}

attempt() {
  local stamp final partial
  stamp="$(date +%Y%m%d-%H%M)"
  final="$DEST/finanzas-$stamp.dump"
  partial="$final.partial"
  rm -f -- "$partial"
  if ! wait_for_vps; then log "VPS $HOST:$PORT not reachable after ${NET_WAIT}s"; return 1; fi
  if ! pull_once "$partial"; then log "pull failed"; rm -f -- "$partial"; return 1; fi
  if [[ ! -s "$partial" ]]; then log "pulled file is empty"; rm -f -- "$partial"; return 1; fi
  if [[ "$(head -c 5 -- "$partial")" != "PGDMP" ]]; then
    log "pulled file is not a pg_dump custom archive (no PGDMP header)"; rm -f -- "$partial"; return 1
  fi
  mv -f -- "$partial" "$final"
  log "stored $(basename "$final") ($(wc -c <"$final") bytes)"
}

rotate() {
  local dumps old
  mapfile -t dumps < <(find "$DEST" -maxdepth 1 -type f -name 'finanzas-????????-????.dump' | sort)
  if ((${#dumps[@]} > KEEP)); then
    for old in "${dumps[@]:0:${#dumps[@]}-KEEP}"; do
      rm -f -- "$old"
      log "rotated away $(basename "$old")"
    done
  fi
}

mkdir -p "$DEST"
chmod 700 "$DEST"
find "$DEST" -maxdepth 1 -type f -name 'finanzas-*.partial' -mmin +60 -delete

exec 9>"$LOCK_FILE"
flock -n 9 || die "another run is in progress" 4

log "starting: host=$HOST attempts=$ATTEMPTS may_suspend=$MAY_SUSPEND"
rc=1
for ((n = 1; n <= ATTEMPTS; n++)); do
  log "attempt $n/$ATTEMPTS"
  if attempt; then rc=0; break; fi
  if ((n < ATTEMPTS)); then sleep "$RETRY_DELAY"; fi
done

if ((rc == 0)); then
  rotate
else
  log "ERROR: giving up for today after $ATTEMPTS attempt(s)"
fi
maybe_suspend
exit "$rc"
