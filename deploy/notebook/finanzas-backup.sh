#!/usr/bin/env bash
# Daily PULL of a fresh PostgreSQL dump from the VPS onto the owner's notebook.
#
# Installed root-owned at /usr/local/bin/finanzas-backup.sh and run by the SYSTEM
# service finanzas-backup.service as user `administrator` (deploy/README.md, 14.6).
# The VPS never connects to the notebook: this script connects out, the VPS key is
# bound to export-latest-backup.sh, which streams a fresh (or very recent) dump.
#
# Per run: wait (bounded) until the VPS answers on its SSH port, pull the dump into
# a temp file (umask 077), reject it if empty, not a pg_dump custom archive (magic
# header "PGDMP") or unreadable by a local pg_restore (when installed), rename it
# atomically to finanzas-YYYYMMDD-HHMM.dump and keep the newest KEEP. Up to ATTEMPTS
# tries spaced RETRY_DELAY seconds apart, then it gives up for the day (non-zero
# exit) instead of looping while the laptop is awake.
#
# Suspending the machine again is NOT done here: this process is unprivileged and
# sandboxed. finanzas-backup-suspend.sh does it from ExecStopPost=+ (deploy/notebook).
#
# Worst case duration: ATTEMPTS * (NET_WAIT + PULL_TIMEOUT) + (ATTEMPTS - 1) * RETRY_DELAY
# = 3 * (150 + 600) + 2 * 300 = 2850 s; the unit's TimeoutStartSec must exceed it.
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
readonly KNOWN_HOSTS="${FINANZAS_BACKUP_KNOWN_HOSTS:-$HOME/.ssh/known_hosts}"
readonly DEST="${FINANZAS_BACKUP_DEST:-$HOME/backups-finanzas}"
readonly KEEP="${FINANZAS_BACKUP_KEEP:-14}"
readonly ATTEMPTS="${FINANZAS_BACKUP_ATTEMPTS:-3}"
readonly RETRY_DELAY="${FINANZAS_BACKUP_RETRY_DELAY:-300}"
readonly NET_WAIT="${FINANZAS_BACKUP_NET_WAIT:-150}"
readonly NET_INTERVAL="${FINANZAS_BACKUP_NET_INTERVAL:-5}"
readonly PULL_TIMEOUT="${FINANZAS_BACKUP_PULL_TIMEOUT:-600}"
readonly PG_RESTORE="${FINANZAS_BACKUP_PG_RESTORE:-pg_restore}"
# systemd sets RUNTIME_DIRECTORY (RuntimeDirectory=finanzas-backup); the /tmp fallback is for manual runs.
readonly LOCK_FILE="${FINANZAS_BACKUP_LOCK:-${RUNTIME_DIRECTORY:-/tmp}/finanzas-backup.lock}"

log() { printf '%s %s\n' "$(date +%Y-%m-%dT%H:%M:%S%z)" "$*"; }
die() { log "ERROR: $*"; exit "${2:-1}"; }

[[ "$KEEP" =~ ^[1-9][0-9]*$ && "$ATTEMPTS" =~ ^[1-9][0-9]*$ ]] || die "KEEP and ATTEMPTS must be positive integers" 2
[[ "$HOST" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || die "FINANZAS_BACKUP_HOST is missing or invalid (/etc/default/finanzas-backup)" 2
[[ "$REMOTE_USER" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || die "FINANZAS_BACKUP_USER is invalid" 2
[[ -r "$KEY" ]] || die "ssh key $KEY is not readable" 2
[[ -r "$KNOWN_HOSTS" ]] || die "known_hosts $KNOWN_HOSTS is not readable (connect once by hand to pin the VPS host key)" 2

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
  # -F /dev/null: ignore any ssh_config, everything relevant is explicit here.
  timeout "$PULL_TIMEOUT" ssh -F /dev/null -T -p "$PORT" -i "$KEY" -o IdentitiesOnly=yes -o BatchMode=yes \
    -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$KNOWN_HOSTS" -o GlobalKnownHostsFile=/dev/null \
    -o ConnectTimeout=10 -o ServerAliveInterval=15 -o ServerAliveCountMax=3 \
    "$REMOTE_USER@$HOST" >"$partial" </dev/null
}

# Cheap structural checks first, then (when pg_restore exists locally) a real parse.
dump_is_valid() {
  local f="$1"
  if [[ ! -s "$f" ]]; then log "pulled file is empty"; return 1; fi
  if [[ "$(head -c 5 -- "$f")" != "PGDMP" ]]; then
    log "pulled file is not a pg_dump custom archive (no PGDMP header)"; return 1
  fi
  if command -v "$PG_RESTORE" >/dev/null 2>&1 && ! "$PG_RESTORE" -l "$f" >/dev/null 2>&1; then
    log "pg_restore -l cannot read the pulled file"; return 1
  fi
}

attempt() {
  local stamp final partial
  stamp="$(date +%Y%m%d-%H%M)"
  final="$DEST/finanzas-$stamp.dump"
  partial="$final.partial"
  rm -f -- "$partial"
  if ! wait_for_vps; then log "VPS $HOST:$PORT not reachable after ${NET_WAIT}s"; return 1; fi
  if ! pull_once "$partial"; then log "pull failed"; rm -f -- "$partial"; return 1; fi
  if ! dump_is_valid "$partial"; then rm -f -- "$partial"; return 1; fi
  mv -f -- "$partial" "$final"
  log "stored $(basename "$final") ($(wc -c <"$final") bytes)"
}

# Names sort chronologically. A stamp more than a day in the future means the clock
# was wrong when it was written: such files are neither counted nor deleted, so a
# bad clock can never push real backups out of the rotation.
rotate() {
  local cutoff dumps=() old f stamp
  cutoff="$(date -d '+1 day' +%Y%m%d-%H%M)"
  while IFS= read -r f; do
    stamp="$(basename "$f")"; stamp="${stamp#finanzas-}"; stamp="${stamp%.dump}"
    [[ "$stamp" > "$cutoff" ]] || dumps+=("$f")
  done < <(find "$DEST" -maxdepth 1 -type f -name 'finanzas-????????-????.dump' | sort)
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

log "starting: host=$HOST attempts=$ATTEMPTS"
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
exit "$rc"
