#!/usr/bin/env bash
# Nightly PostgreSQL backup of the production instance (replaces the in-app H2
# backup job of the interim instance).
#
# Installed root-owned at /opt/mis-finanzas-deploy/backup-postgres.sh and run
# from cron (deploy/README.md, section 14):
#
#   30 3 * * * root /opt/mis-finanzas-deploy/backup-postgres.sh
#
# It runs pg_dump inside the database container (custom format, compressed, no
# owner/privilege statements so it restores into any role), writes the dump to
# a temporary name, checks that pg_restore can read it, and only then moves it
# to its final name. The newest KEEP dumps are kept (14 by default, like the H2
# backups were); older ones are deleted. Nothing is ever printed from the
# database settings or the dump.
#
# Optional: BACKUP_PING_URL=https://... is requested (curl --max-time 10) only after a
# successful backup, for a dead-man's-switch monitor; its failure never fails the backup.
# Stale *.partial files (older than a day) left by an interrupted run are deleted.
#
# The dumps live on the same disk as the database and are NOT encrypted: copy
# them off the box and encrypt the copy (deploy/README.md, section 14).
#
# Restore: see docs/runbook-h2-to-postgres.md ("Restore a PostgreSQL backup").
set -euo pipefail
umask 077

# Overridable for tests (and for a different host layout).
readonly CONTAINER="${FINANZAS_BACKUP_CONTAINER:-mis-finanzas-prod-db}"
readonly BACKUP_DIR="${FINANZAS_BACKUP_DIR:-/var/backups/mis-finanzas}"
readonly KEEP="${FINANZAS_BACKUP_KEEP:-14}"
# Optional dead-man's switch: pinged only after a fully successful backup, so a monitor
# (healthchecks.io style) alerts when backups stop arriving. A failed ping never fails the backup.
readonly PING_URL="${BACKUP_PING_URL:-}"
readonly LOCK_WAIT="${FINANZAS_BACKUP_LOCK_WAIT:-300}"
# The timestamp makes names sort chronologically; TZ decides the clock used.
readonly STAMP="${FINANZAS_BACKUP_STAMP:-$(TZ=Europe/Madrid date +%Y%m%d-%H%M)}"

log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
die() { log "ERROR: $*"; exit "${2:-1}"; }

[[ "$KEEP" =~ ^[1-9][0-9]*$ ]] || die "FINANZAS_BACKUP_KEEP must be a positive integer" 2
[[ "$LOCK_WAIT" =~ ^[0-9]+$ ]] || die "FINANZAS_BACKUP_LOCK_WAIT must be a number of seconds" 2
[[ "$STAMP" =~ ^[0-9]{8}-[0-9]{4}$ ]] || die "invalid backup timestamp" 2

[[ -z "$PING_URL" || "$PING_URL" =~ ^https?://[^[:space:]]+$ ]] || die "BACKUP_PING_URL must be an http(s) URL" 2

mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"

# Cron, the pre-deploy backup and the notebook export can overlap: serialize them,
# otherwise two runs in the same minute would clobber the same .partial file.
exec 9>"$BACKUP_DIR/.lock"
flock -w "$LOCK_WAIT" 9 || die "another backup is still running after ${LOCK_WAIT}s" 5

readonly FINAL="$BACKUP_DIR/finanzas-$STAMP.dump"
readonly PARTIAL="$FINAL.partial"
cleanup() { rm -f "$PARTIAL"; }
trap cleanup EXIT

# Credentials never leave the container: the official image trusts local socket
# connections and exposes POSTGRES_USER / POSTGRES_DB in its own environment.
docker exec "$CONTAINER" sh -c \
  'exec pg_dump --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --format=custom --no-owner --no-privileges' \
  >"$PARTIAL" || die "pg_dump failed in container $CONTAINER" 3

[[ -s "$PARTIAL" ]] || die "pg_dump produced an empty file" 3

# A dump that cannot be listed cannot be restored: do not keep it.
docker exec -i "$CONTAINER" pg_restore --list <"$PARTIAL" >/dev/null || die "pg_restore cannot read the new dump" 4

mv -f "$PARTIAL" "$FINAL"
log "wrote $(basename "$FINAL") ($(wc -c <"$FINAL") bytes)"

# Leftovers of an interrupted run (the trap cannot run after a kill): older than a day, never a running one.
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'finanzas-*.partial' -mtime +0 -delete

# Rotation: names sort chronologically, newest last; drop everything but the newest KEEP.
mapfile -t dumps < <(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'finanzas-????????-????.dump' | sort)
if ((${#dumps[@]} > KEEP)); then
  for old in "${dumps[@]:0:${#dumps[@]}-KEEP}"; do
    rm -f -- "$old"
    log "rotated away $(basename "$old")"
  done
fi
log "done: $((${#dumps[@]} > KEEP ? KEEP : ${#dumps[@]})) backup(s) kept in $BACKUP_DIR"

if [[ -n "$PING_URL" ]]; then
  curl -fsS --max-time 10 "$PING_URL" >/dev/null || log "WARNING: the success ping failed (the backup itself is fine)"
fi
