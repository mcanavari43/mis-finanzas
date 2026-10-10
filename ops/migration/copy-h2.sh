#!/usr/bin/env bash
# Step of docs/runbook-h2-to-postgres.md: copies the interim instance's H2
# database file out of its Docker volume into a work directory, for the import.
#
#   FINANZAS_APP_IMAGE=ghcr.io/mcanavari43/mis-finanzas:sha-abc1234 \
#     ops/migration/copy-h2.sh <work-dir>
#
# Read-only on the volume (mounted :ro): the original stays untouched, which is
# what makes the cutover reversible. Refuses to run while the old app container
# is running, because a copy of an open H2 file may be inconsistent: stop it
# first (`docker stop mis-finanzas-prod`). The copy is owned by you, mode 600.
# Any image that has `sh`, `cp` and `chown` works; the app image is already on
# the host, so it is the default choice.
set -euo pipefail
umask 077

readonly OLD_CONTAINER="${FINANZAS_OLD_CONTAINER:-mis-finanzas-prod}"
readonly VOLUME="${FINANZAS_H2_VOLUME:-mis-finanzas-prod-data}"
readonly IMAGE="${FINANZAS_APP_IMAGE:-}"

die() { printf 'ERROR: %s\n' "$*" >&2; exit "${2:-1}"; }

[[ $# -eq 1 ]] || die "usage: ${0##*/} <work-dir>" 2
[[ -n "$IMAGE" ]] || die "set FINANZAS_APP_IMAGE to an image that is already on this host (the app image)" 2
readonly WORK="$1"
[[ "$WORK" =~ ^/[A-Za-z0-9_./-]+$ ]] || die "the work directory must be an absolute path of letters, digits and _ . / - only" 2

running="$(docker ps --quiet --filter "name=^/${OLD_CONTAINER}\$" --filter status=running)"
[[ -z "$running" ]] || die "container $OLD_CONTAINER is still running: stop it first (docker stop $OLD_CONTAINER)" 3

docker volume inspect "$VOLUME" >/dev/null 2>&1 || die "volume $VOLUME does not exist" 3

mkdir -p "$WORK"
[[ ! -e "$WORK/expenses.mv.db" ]] || die "$WORK/expenses.mv.db already exists: use an empty work directory" 3

# Root inside the throwaway container so the app user's 750 directory can be read;
# the copy is handed to the invoking user right away.
docker run --rm --user 0 \
  --volume "$VOLUME:/data:ro" --volume "$WORK:/out" \
  --env "HOST_UID=$(id -u)" --env "HOST_GID=$(id -g)" \
  --entrypoint sh "$IMAGE" -c \
  'test -f /data/expenses.mv.db || { echo "no /data/expenses.mv.db in the volume" >&2; exit 4; }
   cp /data/expenses.mv.db /out/expenses.mv.db &&
   chown "$HOST_UID:$HOST_GID" /out/expenses.mv.db &&
   chmod 600 /out/expenses.mv.db' || die "could not copy the H2 file out of volume $VOLUME" 4

[[ -s "$WORK/expenses.mv.db" ]] || die "the copy is empty" 4
printf 'copied %s from volume %s\n' "$WORK/expenses.mv.db" "$VOLUME"
sha256sum "$WORK/expenses.mv.db"
