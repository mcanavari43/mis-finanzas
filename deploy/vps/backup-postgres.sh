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
# The timestamp makes names sort chronologically; TZ decides the clock used.
readonly STAMP="${FINANZAS_BACKUP_STAMP:-$(TZ=Europe/Madrid date +%Y%m%d-%H%M)}"

log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
die() { log "ERROR: $*"; exit "${2:-1}"; }

[[ "$KEEP" =~ ^[1-9][0-9]*$ ]] || die "FINANZAS_BACKUP_KEEP must be a positive integer" 2
[[ "$STAMP" =~ ^[0-9]{8}-[0-9]{4}$ ]] || die "invalid backup timestamp" 2

mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"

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

# Rotation: names sort chronologically, newest last; drop everything but the newest KEEP.
mapfile -t dumps < <(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'finanzas-????????-????.dump' | sort)
if ((${#dumps[@]} > KEEP)); then
  for old in "${dumps[@]:0:${#dumps[@]}-KEEP}"; do
    rm -f -- "$old"
    log "rotated away $(basename "$old")"
  done
fi
log "done: $((${#dumps[@]} > KEEP ? KEEP : ${#dumps[@]})) backup(s) kept in $BACKUP_DIR"
