# Runbook: interim H2 instance to multi-user PostgreSQL

Moves the data of the interim single-user instance (H2 file on a Docker volume,
nginx basic auth, no accounts) into the multi-user production stack
(`deploy/prod/compose.yml`: the app on the `prod` profile plus PostgreSQL).
It is the data part of the cutover in `deploy/README.md`, section 14; read that
section first for the surrounding steps (secrets, nginx, smoke check).

Requirement R10.3 of the multi-user change: owner data migrates under the
owner's `user_id`, ids preserved, sequences reset, counts and sums verified.

## Why the database cannot simply be upgraded in place

The interim instance's H2 database has Flyway V1 applied with the checksum of
the old `V1__initial_schema.sql` (it used an H2-only `ENUM` type). The
multi-user work rewrote V1 to be portable (`VARCHAR` plus `CHECK`), so the new
image refuses to start on that database (checksum mismatch), and the new
`prod` profile never baselines or repairs. The data is copied instead:

- **Source**: the old H2 file, schema of Flyway V1..V3 (single tenant, no
  users): `categories`, `transactions`, `category_budgets`.
- **Target**: an empty PostgreSQL that the new app has just migrated (V1..V8),
  with the owner account created by the app's bootstrap from `APP_ADMIN_EMAIL` /
  `APP_ADMIN_PASSWORD`.
- **Tool**: `LegacyDataImporter`, a main class shipped in the app image. It
  reads the H2 copy read-only, inserts every row with its original id and
  `user_id` = the owner, in one transaction, compares counts and per-currency
  sums with the source, and only then (and only for `apply`) commits and moves
  the id sequences above the imported ids. It refuses a target that already
  holds financial data. Wrapper scripts: `ops/migration/copy-h2.sh` and
  `ops/migration/import.sh`; independent checks: `ops/migration/verify.sql`.

What is **not** migrated, on purpose: nothing else exists in the old database
that the new app needs. The old API keys were global environment variables:
**after the cutover the owner must enter the provider key again in
`/settings`** (it is stored encrypted per user with `APP_MASTER_KEY`).

## Before the maintenance window

1. The CI image of the code you are deploying exists (`sha-<shortsha>`) and the
   VPS checkout is on it (`deploy/README.md` 12.1). Note the sha: `IMAGE_TAG`
   below.
2. `deploy/prod/.env` is ready (`deploy/prod/.env.example`): the old values plus
   `POSTGRES_*`. Secrets are in Bitwarden (`deploy/README.md` 14.1).
3. The PostgreSQL image is on the host (compose runs with `--pull never`):

   ```bash
   cd /opt/mis-finanzas
   sudo -u finanzas-deploy docker compose -f deploy/prod/compose.yml pull postgres
   ```

4. **Write down what the old instance shows**, as a check that does not depend
   on the importer: open the dashboard and note the number of transactions (the
   ledger count), this year's income and expense totals per currency, and one or
   two budgets. You will compare them at the end.
5. Record what runs now, for the rollback:

   ```bash
   docker inspect --format '{{.Config.Image}}' mis-finanzas-prod      # the old image
   cat /var/lib/mis-finanzas-deploy/prod.tag                           # the old sha (may be absent)
   ```

   Keep both lines in Bitwarden or a note: they are the way back.
6. **Back up the old `.env`** (the rollback needs its provider keys and the
   old settings) and leave its retired lines in place until `deploy/README.md`
   14.8:

   ```bash
   cd /opt/mis-finanzas
   sudo cp -a deploy/prod/.env /root/finanzas-env.pre-multiuser.bak
   sudo chmod 600 /root/finanzas-env.pre-multiuser.bak
   ```

7. **Have everything on the host before the site goes down**, and check the
   machine has room (PostgreSQL is limited to 512 MB, the app to 768 MB, the
   importer to 512 MB):

   ```bash
   sudo docker pull ghcr.io/mcanavari43/mis-finanzas:sha-<shortsha>             # the new app image
   docker image inspect <the old image from step 5> --format '{{.Id}}'          # the old image must still exist
   free -m
   docker stats --no-stream
   df -h /var/lib/docker /root /var/backups
   ```

   If the old image is missing, stop here: the rollback would need a rebuild.

## Steps (maintenance window, about 20 minutes)

The site is down from step 2 until step 6.

### 1. Make sure nobody is writing

You are the only user of the interim instance. Close the app on your phone.

### 2. Stop the old app and take a safety archive

```bash
docker stop mis-finanzas-prod          # graceful: H2 closes its file cleanly
docker ps --filter name=^/mis-finanzas-prod$    # must list nothing running

# A tarball of the whole old volume (database and its nightly zips). Mode 600.
sudo sh -c 'umask 077; tar -C /var/lib/docker/volumes/mis-finanzas-prod-data/_data -czf /root/finanzas-h2-precutover-$(date +%Y%m%d-%H%M).tgz .'
ls -l /root/finanzas-h2-precutover-*.tgz
```

**Verify the archive, then copy it off the VPS. Both are mandatory before step 3.**

```bash
df -h /root                                              # room left after the archive
sudo tar -tzf /root/finanzas-h2-precutover-*.tgz >/dev/null && echo "archive readable"
sudo sha256sum /root/finanzas-h2-precutover-*.tgz        # note the hash
# from your PC, encrypted, then compare the hash of the copy with the one above:
ssh <you>@<VPS_HOST> 'sudo cat /root/finanzas-h2-precutover-<stamp>.tgz' | age -r <your age public key> -o finanzas-h2-precutover.tgz.age
```

Do not continue until the off-box copy exists and `tar -tzf` succeeded.

### 3. Copy the H2 file to a work directory

```bash
cd /opt/mis-finanzas
export WORK="$HOME/h2-migration"        # a directory only you can read
FINANZAS_APP_IMAGE=ghcr.io/mcanavari43/mis-finanzas:sha-<shortsha> \
  ops/migration/copy-h2.sh "$WORK"
```

The script refuses to run while the old container is up, mounts the volume
read-only, hands you the copy (mode 600) and prints its SHA-256. The original
volume is never modified by any later step.

### 4. Start the new stack on an empty PostgreSQL

Either run the "Deploy prod" workflow with the same `sha-<shortsha>` (it also
records the tag, so later deploys have a rollback anchor):

```bash
gh workflow run deploy-prod.yml -R mcanavari43/mis-finanzas -f image_tag=sha-<shortsha>
```

or start it by hand (`IMAGE_TAG=local ... --build` instead of the registry image
if the host cannot pull):

```bash
cd /opt/mis-finanzas
sudo -u finanzas-deploy env IMAGE_TAG=sha-<shortsha> \
  docker compose -f deploy/prod/compose.yml up -d --no-build --pull never
```

PostgreSQL becomes healthy first, then the app starts, Flyway creates V1..V8 and
the owner account is created. Check:

```bash
docker compose -f deploy/prod/compose.yml ps                        # both healthy
curl -fsS http://127.0.0.1:9201/actuator/health                      # {"status":"UP"}
docker logs mis-finanzas-prod 2>&1 | grep -E "Created the first admin|Successfully applied"
```

If the app exits at startup, its log names the missing variable
(`APP_MASTER_KEY`, `APP_PUBLIC_BASE_URL`, `APP_ADMIN_EMAIL` / `APP_ADMIN_PASSWORD`);
fix `deploy/prod/.env` and `up -d` again. Nothing has been imported yet, so
this is safe to repeat. (Do not trust the deploy script's automatic rollback
across this cutover: it would start the old image against the new compose file.
Use the rollback below.)

### 5. Dry run of the import

```bash
cd /opt/mis-finanzas
IMAGE_TAG=sha-<shortsha> ops/migration/import.sh dry-run "$WORK"
```

Expected output, with your numbers:

```
categories: 12
transactions: 842
budgets: 5
  transactions EXPENSE/EUR: 790 rows, sum 15234.50
  transactions INCOME/EUR: 52 rows, sum 41000.00
  budgets EUR: 5 rows, sum 1350.00
VERIFIED: source and target counts and sums match
DRY RUN: nothing was written to the target.
```

Budgets are versioned by month in the new application. The import writes each source budget with
`effective_from = 1900-01-01`, so it applies to every month, exactly as before; the sums above are over the limits.

Compare the counts with the numbers you wrote down in step 4 of "Before". A
`FAILED:` line explains itself (owner missing or not an enabled admin, target
not empty, a row the schema rejects, a count or sum that differs). Nothing is
written by a dry run, so fix the cause and repeat.

If a real `apply` (or a repeated dry run after an earlier `apply`) says
`The target table ... is not empty`, the new database already holds financial
data, usually from an earlier apply or from entries made in the new app. Before
go-live only, you may recreate the PostgreSQL volume and start again from step 4:

```bash
cd /opt/mis-finanzas
docker compose -f deploy/prod/compose.yml stop app
docker compose -f deploy/prod/compose.yml rm -sf postgres
docker volume rm mis-finanzas-prod-pgdata      # the NEW database volume only, never mis-finanzas-prod-data
```

Never do this after real use of the new instance: take a backup instead.

### 6. Import for real

```bash
IMAGE_TAG=sha-<shortsha> ops/migration/import.sh apply "$WORK"
```

The same output ends with `COMMITTED`. The import is one transaction: if any
row fails or any count/sum differs, nothing is committed.

### 7. Reset check and second opinion

```bash
docker exec -i mis-finanzas-prod-db sh -c \
  'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc' < ops/migration/verify.sql
```

- The row counts and totals match the importer's output and your notes.
- In the sequence section, `next_id` is greater than `max_id` for all three
  tables (new rows will not collide with imported ids).
- Both "must be 0" queries return 0.

`verify.sql` is the semantic check (counts, totals per currency, sequences,
ownership). The importer verifies counts and sums itself; neither proves every
text field byte for byte, so also do the browser comparison in step 8.

Now that the owner exists and the data is imported, **delete `APP_ADMIN_EMAIL`
and `APP_ADMIN_PASSWORD` from `deploy/prod/.env`** and recreate the app
(`deploy/README.md` 14.4); they are only read while the database has no accounts.

### 8. Switch nginx and check from outside

Follow `deploy/README.md` 14.3 (nginx: remove basic auth and the remember-device
bits, install the new files, reload) and 14.5 (smoke check). Then, in a browser:

1. Sign in as the owner (`APP_ADMIN_EMAIL`).
2. The dashboard, the ledger and the budgets show the figures you noted before.
3. Add one test transaction and delete it (new ids must not collide).
4. Open `/settings` and **enter the provider key again**; upload a receipt.

### 9. Leave the old data alone

> **Do not run `docker compose down -v`, `docker volume prune` or
> `docker system prune --volumes` while the rollback window is open.** The old
> volume is not used by the running stack, so prune treats it as unused and
> deletes it.

The old volume `mis-finanzas-prod-data`, the tarball from step 2 and the work
directory copy stay until you are sure (suggestion: two weeks). The new compose
file does not declare the old volume, so `docker compose down` and `up` never
touch it. Delete the work directory copy when you are done, since it holds your
financial data unencrypted:

```bash
shred -u "$WORK/expenses.mv.db" 2>/dev/null || rm -f "$WORK/expenses.mv.db"
rmdir "$WORK"
```

## Rollback

### The import or the new stack failed (before step 8)

Nothing in the old volume has changed. Bring the old instance back
(and the old settings: the old image needs its provider keys):

```bash
sudo cp -a /root/finanzas-env.pre-multiuser.bak /opt/mis-finanzas/deploy/prod/.env
sudo chown finanzas-deploy:finanzas-deploy /opt/mis-finanzas/deploy/prod/.env && sudo chmod 600 /opt/mis-finanzas/deploy/prod/.env
```

```bash
cd /opt/mis-finanzas
docker compose -f deploy/prod/compose.yml down            # never add -v
git show checkpoint/main-2026-10-09:deploy/prod/compose.yml > deploy/prod/compose.h2-rollback.yml
sudo -u finanzas-deploy env IMAGE_TAG=<the old sha from "Before" step 5> \
  docker compose -f deploy/prod/compose.h2-rollback.yml up -d --no-build --pull never
```

(If the old image is gone from the host: `git checkout --detach checkpoint/main-2026-10-09`,
`IMAGE_TAG=local ... up -d --build`, then check out your branch again.) The old
nginx block stays in place until step 8, so the site works exactly as before.
Once step 8 has been done, restore the nginx backups first (`deploy/README.md` 14.7).

### After users or the owner have created data in the new instance

The old instance knows nothing about it. Before going back, take a PostgreSQL
backup (`deploy/vps/backup-postgres.sh`) and accept that anything entered since
the cutover has to be re-entered by hand in the old one. Prefer fixing forward.

## Restore a PostgreSQL backup

`deploy/vps/backup-postgres.sh` writes `finanzas-<yyyymmdd-HHMM>.dump` files
(custom format) to `/var/backups/mis-finanzas`. To restore one over the running
database, all or nothing (stop the app so nothing writes meanwhile):

```bash
cd /opt/mis-finanzas
docker compose -f deploy/prod/compose.yml stop app
docker exec -i mis-finanzas-prod-db sh -c \
  'exec pg_restore --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --clean --if-exists --no-owner --single-transaction --exit-on-error' \
  < /var/backups/mis-finanzas/finanzas-<stamp>.dump
docker compose -f deploy/prod/compose.yml start app
```

The `--clean --if-exists --single-transaction` options replace the current
objects in one transaction, so a failed restore leaves the database as it was.
The same options are exercised against a real PostgreSQL by `PostgresBackupRestoreIT`
in CI. Restoring is not the same as the H2 backups of the interim instance: the
dumps do not contain the `APP_MASTER_KEY`, so keep that key in Bitwarden.

## Reference: the importer by hand

`ops/migration/import.sh` only wraps this; use it directly if the wrapper does
not fit your host. Settings come from the environment (the password never on a
command line):

```bash
docker run --rm --user "$(id -u):$(id -g)" --network mis-finanzas-prod_db \
  --volume "$WORK:/legacy" --tmpfs /tmp \
  --env LEGACY_H2_PATH=/legacy/expenses \
  --env TARGET_URL=jdbc:postgresql://postgres:5432/<POSTGRES_DB> \
  --env TARGET_USER=<POSTGRES_USER> --env TARGET_PASSWORD --env OWNER_EMAIL=<APP_ADMIN_EMAIL> \
  --entrypoint java ghcr.io/mcanavari43/mis-finanzas:sha-<shortsha> \
  -Dloader.main=com.misfinanzas.expensetracker.migration.LegacyDataImporter \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher --dry-run
```

Exit codes: 0 done, 1 failed (nothing committed), 2 wrong usage. `--dry-run`
and `--apply` are mutually exclusive and one of them is required.
