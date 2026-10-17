#!/usr/bin/env bash
# Streams a fresh PostgreSQL dump to stdout, for the owner's notebook to PULL over SSH.
#
# Installed root-owned at /opt/mis-finanzas-deploy/export-latest-backup.sh. The
# notebook's key sits in the VPS `administrator` user's authorized_keys, bound to it:
#
#   restrict,command="sudo -n /opt/mis-finanzas-deploy/export-latest-backup.sh" ssh-ed25519 AAAA... finanzas-backup@srv-dell
#
# and sudoers lets that user run exactly this one script, without arguments
# (deploy/README.md, 14.6). Unless the newest dump is younger than 30 minutes it
# runs backup-postgres.sh first (so the dump is fresh and verified with
# pg_restore --list), then writes the newest finanzas-YYYYMMDD-HHMM.dump to stdout. All logging goes to stderr: stdout is
# the dump and nothing else. Nothing is ever read from the caller.
set -euo pipefail
umask 077

readonly BACKUP_SCRIPT="${FINANZAS_EXPORT_BACKUP_SCRIPT:-/opt/mis-finanzas-deploy/backup-postgres.sh}"
readonly BACKUP_DIR="${FINANZAS_BACKUP_DIR:-/var/backups/mis-finanzas}"
readonly MIN_AGE_MIN="${FINANZAS_EXPORT_MIN_AGE_MIN:-30}"

log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2; }
die() { log "ERROR: $*"; exit "${2:-1}"; }

newest_dump() { find "$BACKUP_DIR" -maxdepth 1 -type f -name 'finanzas-????????-????.dump' | sort | tail -n 1; }

# Rate limit: every export would otherwise create (and rotate in) a new dump, so a
# runaway or hostile puller could flush the VPS history. A dump younger than
# MIN_AGE_MIN minutes (e.g. the nightly cron or a pre-deploy backup) is streamed as is.
newest="$(newest_dump)"
if [[ -n "$newest" && -s "$newest" && -n "$(find "$newest" -mmin "-$MIN_AGE_MIN")" ]]; then
  log "newest dump is younger than ${MIN_AGE_MIN} minutes: not taking a new backup"
else
  "$BACKUP_SCRIPT" </dev/null >&2 || die "backup-postgres.sh failed" 3
  newest="$(newest_dump)"
fi
[[ -n "$newest" && -s "$newest" ]] || die "no dump found in $BACKUP_DIR" 4

log "exporting $(basename "$newest")"
cat -- "$newest"
