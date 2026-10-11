#!/usr/bin/env bash
# GDPR access/portability request: writes everything stored about one account to a JSON file.
# See docs/machete-operaciones.md, "Pedidos de privacidad (RGPD)".
#
#   ops/gdpr/export-user.sh <email> <outfile>
#
# Runs ops/gdpr/export-user.sql (read-only) with psql inside the database container, using the
# container's own POSTGRES_USER/POSTGRES_DB: no password is read or passed. The container is
# mis-finanzas-prod-db; set FINANZAS_DB_CONTAINER=mis-finanzas-staging-db for staging.
# The output file is created with mode 600 and never overwritten. Run with sudo only if your user
# cannot use docker; the file is then handed back to you (SUDO_UID/SUDO_GID).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly SQL="${HERE}/export-user.sql"
readonly DB_CONTAINER="${FINANZAS_DB_CONTAINER:-mis-finanzas-prod-db}"

die() { printf 'ERROR: %s\n' "$1" >&2; exit "${2:-1}"; }

[[ $# -eq 2 ]] || die "usage: ${0##*/} <email> <outfile>" 2
email="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
readonly email
readonly OUT="$2"
# The email reaches psql as a variable through sh -c: accept plain address characters only.
[[ "${email}" =~ ^[a-z0-9._%+-]+@[a-z0-9-]+(\.[a-z0-9-]+)+$ ]] || die "not a valid email address: $1" 2
[[ "${DB_CONTAINER}" =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || die "FINANZAS_DB_CONTAINER is not a valid container name" 2
[[ -n "${OUT}" ]] || die "the output file name is empty" 2
[[ ! -e "${OUT}" ]] || die "${OUT} already exists: choose another name (it is never overwritten)" 2
[[ -d "$(dirname "${OUT}")" ]] || die "the directory of ${OUT} does not exist" 2
[[ -f "${SQL}" ]] || die "${SQL} not found" 2

umask 077
set +e
# shellcheck disable=SC2016  # $POSTGRES_USER, $POSTGRES_DB and $1 are expanded by sh inside the container
docker exec -i "${DB_CONTAINER}" sh -c \
  'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc --quiet --set=email="$1"' \
  sh "${email}" <"${SQL}" >"${OUT}"
rc=$?
set -e
if [[ "${rc}" -ne 0 ]] || [[ ! -s "${OUT}" ]] || [[ "$(head -c 1 "${OUT}")" != "{" ]]; then
  rm -f "${OUT}"
  die "the export failed (exit ${rc}); nothing was written" "$(( rc == 0 ? 1 : rc ))"
fi
chmod 600 "${OUT}"
if [[ -n "${SUDO_UID:-}" ]] && [[ -n "${SUDO_GID:-}" ]]; then
  chown "${SUDO_UID}:${SUDO_GID}" "${OUT}"
fi

printf 'Exported %s from %s to %s (%s bytes, mode 600).\n' "${email}" "${DB_CONTAINER}" "${OUT}" "$(wc -c <"${OUT}" | tr -d ' ')"
printf 'Send it through a private channel, then delete it: shred -u %s\n' "${OUT}"
