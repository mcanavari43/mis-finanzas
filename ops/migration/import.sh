#!/usr/bin/env bash
# Step of docs/runbook-h2-to-postgres.md: runs the legacy data importer (a main
# class inside the application image) against the copied H2 file and the new
# PostgreSQL, over the stack's internal database network.
#
#   IMAGE_TAG=sha-abc1234 ops/migration/import.sh dry-run <work-dir>
#   IMAGE_TAG=sha-abc1234 ops/migration/import.sh apply   <work-dir>
#
# dry-run does everything (read, insert, verify counts and sums) and rolls back.
# apply does the same and commits. Both refuse a target that already holds
# financial data, and the owner must already exist: start the new stack once so
# the owner is created from APP_ADMIN_EMAIL.
#
# Settings are read from deploy/prod/.env (override with FINANZAS_ENV_FILE):
# POSTGRES_DB, POSTGRES_USER, POSTGRES_PASSWORD and APP_ADMIN_EMAIL (the owner;
# override with OWNER_EMAIL). The password is passed to the container through the
# environment, never on a command line.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly ENV_FILE="${FINANZAS_ENV_FILE:-$HERE/../../deploy/prod/.env}"
readonly NETWORK="${FINANZAS_DB_NETWORK:-mis-finanzas-prod_db}"
readonly DB_CONTAINER="${FINANZAS_DB_CONTAINER:-mis-finanzas-prod-db}"
readonly IMAGE_REPO="ghcr.io/mcanavari43/mis-finanzas"

die() { printf 'ERROR: %s\n' "$*" >&2; exit "${2:-1}"; }

# env_value <KEY>: the value from the .env file, without surrounding quotes.
env_value() {
  local line
  line="$(grep -E "^$1=" "$ENV_FILE" | tail -n 1 || true)"
  line="${line#*=}"
  if [[ "$line" =~ ^\'(.*)\'$ || "$line" =~ ^\"(.*)\"$ ]]; then line="${BASH_REMATCH[1]}"; fi
  printf '%s' "$line"
}

[[ $# -eq 2 ]] || die "usage: IMAGE_TAG=sha-<shortsha> ${0##*/} <dry-run|apply> <work-dir>" 2
case "$1" in
  dry-run) mode="--dry-run" ;;
  apply) mode="--apply" ;;
  *) die "the first argument must be dry-run or apply" 2 ;;
esac
readonly WORK="$2"
# These values end up in a JDBC URL, a bind mount and docker arguments: accept plain characters only.
[[ "$WORK" =~ ^/[A-Za-z0-9_./-]+$ ]] || die "the work directory must be an absolute path of letters, digits and _ . / - only" 2
[[ "${IMAGE_TAG:-}" =~ ^(sha-[0-9a-f]{7,40}|local)$ ]] || die "set IMAGE_TAG to the image of the new stack (sha-<shortsha> or local)" 2
[[ -f "$WORK/expenses.mv.db" ]] || die "$WORK/expenses.mv.db not found: run ops/migration/copy-h2.sh first" 2
[[ -f "$ENV_FILE" ]] || die "settings file $ENV_FILE not found" 2

db="$(env_value POSTGRES_DB)"
user="$(env_value POSTGRES_USER)"
TARGET_PASSWORD="$(env_value POSTGRES_PASSWORD)"
owner="${OWNER_EMAIL:-$(env_value APP_ADMIN_EMAIL)}"
[[ -n "$db" ]] || die "POSTGRES_DB is empty in $ENV_FILE" 2
[[ -n "$user" ]] || die "POSTGRES_USER is empty in $ENV_FILE" 2
[[ -n "$TARGET_PASSWORD" ]] || die "POSTGRES_PASSWORD is empty in $ENV_FILE" 2
[[ -n "$owner" ]] || die "APP_ADMIN_EMAIL is empty in $ENV_FILE (or set OWNER_EMAIL)" 2
[[ "$db" =~ ^[A-Za-z0-9_]+$ ]] || die "POSTGRES_DB may contain only letters, digits and _" 2
[[ "$user" =~ ^[A-Za-z0-9_]+$ ]] || die "POSTGRES_USER may contain only letters, digits and _" 2
[[ "$owner" =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+$ ]] || die "the owner email contains characters that are not allowed or is not an email" 2
export TARGET_PASSWORD

health="$(docker inspect --format '{{.State.Health.Status}}' "$DB_CONTAINER" 2>/dev/null || true)"
[[ "$health" == "healthy" ]] || die "the database container $DB_CONTAINER is not healthy (status: ${health:-missing}): start the new stack first" 3

# The copy is owned by the invoking user (mode 600), so the container runs as that user.
docker run --rm \
  --user "$(id -u):$(id -g)" \
  --network "$NETWORK" \
  --volume "$WORK:/legacy" \
  --tmpfs /tmp   --memory 512m \
  --env "LEGACY_H2_PATH=/legacy/expenses" \
  --env "TARGET_URL=jdbc:postgresql://postgres:5432/$db" \
  --env "TARGET_USER=$user" \
  --env TARGET_PASSWORD \
  --env "OWNER_EMAIL=$owner" \
  --entrypoint java \
  "$IMAGE_REPO:$IMAGE_TAG" \
  -Dloader.main=com.misfinanzas.expensetracker.migration.LegacyDataImporter \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher "$mode"
