#!/usr/bin/env bash
# GDPR erasure request: deletes one account and all its data, after you type the email again.
# See docs/machete-operaciones.md, "Pedidos de privacidad (RGPD)". Export first:
#
#   ops/gdpr/export-user.sh <email> <outfile>
#   ops/gdpr/delete-user.sh <email>
#
# Runs ops/gdpr/delete-user.sql with psql inside the database container (one transaction; it
# refuses the last enabled admin and prints what it deleted). No password is read or passed.
# The container is mis-finanzas-prod-db; set FINANZAS_DB_CONTAINER=mis-finanzas-staging-db for
# staging. The confirmation is read from standard input.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly SQL="${HERE}/delete-user.sql"
readonly DB_CONTAINER="${FINANZAS_DB_CONTAINER:-mis-finanzas-prod-db}"

die() { printf 'ERROR: %s\n' "$1" >&2; exit "${2:-1}"; }

[[ $# -eq 1 ]] || die "usage: ${0##*/} <email>" 2
email="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
readonly email
# The email reaches psql as a variable through sh -c: accept plain address characters only.
[[ "${email}" =~ ^[a-z0-9._%+-]+@[a-z0-9-]+(\.[a-z0-9-]+)+$ ]] || die "not a valid email address: $1" 2
[[ "${DB_CONTAINER}" =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || die "FINANZAS_DB_CONTAINER is not a valid container name" 2
[[ -f "${SQL}" ]] || die "${SQL} not found" 2

cat >&2 <<EOF
This PERMANENTLY deletes the account ${email} in ${DB_CONTAINER}, with its transactions,
categories, budgets, AI settings, remember-me logins and links. It cannot be undone
(only the nightly backups keep a copy, for up to 14 days).
Export the data first if the person asked for a copy:
  ops/gdpr/export-user.sh ${email} <outfile>
EOF
printf 'Type the email again to confirm: ' >&2
typed=""
IFS= read -r typed || true
typed="$(printf '%s' "${typed}" | tr '[:upper:]' '[:lower:]')"
if [[ "${typed}" != "${email}" ]]; then
  die "the confirmation does not match: nothing was deleted" 4
fi

set +e
# shellcheck disable=SC2016  # $POSTGRES_USER, $POSTGRES_DB, $1 and $2 are expanded by sh inside the container
docker exec -i "${DB_CONTAINER}" sh -c \
  'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc --quiet --set=email="$1" --set=confirm="$2"' \
  sh "${email}" "${typed}" <"${SQL}"
rc=$?
set -e
[[ "${rc}" -eq 0 ]] || die "the deletion failed or was refused (exit ${rc}); nothing was deleted" "${rc}"
printf 'Done. Reply to the person, and note the date in your request log.\n'
