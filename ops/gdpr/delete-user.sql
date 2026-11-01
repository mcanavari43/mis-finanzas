-- GDPR erasure: deletes ONE account and everything that belongs to it, in a single transaction.
-- See docs/machete-operaciones.md, "Pedidos de privacidad (RGPD)". Export first
-- (ops/gdpr/export-user.sh). Usually run through ops/gdpr/delete-user.sh; by hand:
--
--   docker exec -i mis-finanzas-prod-db sh -c \
--     'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc -v email=person@example.org -v confirm=person@example.org' \
--     < ops/gdpr/delete-user.sql
--
-- Refuses, changing nothing, when:
--   * confirm is not the same email (compared trimmed and lower-cased, like the stored emails);
--   * no account has that email;
--   * the account is the last enabled admin (nobody could administer the instance afterwards);
--   * the account (an admin) issued invitation or reset links that are still usable: revoke them in
--     the admin pages first, so nobody is left holding a link that silently stopped working.
-- Any error rolls everything back (ON_ERROR_STOP, one transaction). Prints what it deleted.
--
-- What happens to each table (V1..V18 have no ON DELETE CASCADE except user_ai_settings and ingest_token):
--   transactions, transaction_series,           deleted (user_id); in this order because of the
--   category_budgets, categories                composite (category_id, user_id) and
--                                               (series_id, user_id) foreign keys
--   user_ai_settings                            deleted (user_id)
--   ingest_token                                deleted (user_id), revoked ones included; the table also
--                                               cascades, the explicit delete keeps this notice
--   persistent_logins                           deleted (username = the email; no foreign key)
--   account_token                               deleted where user_id is the account (its reset
--                                               links) or created_by is the account (links it issued
--                                               as an admin, all already spent: see the refusal above)
--   account_audit, target_user_id = account     ANONYMISED: target_user_id is set to NULL. The row
--                                               keeps the administrator's own record (which action,
--                                               when, by which admin) but no longer points at the
--                                               deleted person; the admin pages already show a NULL
--                                               target (as for invitations).
--   account_audit, actor_user_id = account      DELETED: actor_user_id is a foreign key, and setting it
--                                               to NULL (V12 allows that for visitors) would turn a
--                                               person's action into an anonymous one (the detail is
--                                               only a reference such as invitation:7, never a name).
--                                               These are that admin's actions, or the person's own
--                                               "registered with an invitation" and "used a reset
--                                               link" events.
--   users                                       deleted last
-- Rows of other accounts are never changed, except the audit anonymisation above (an admin's log
-- entry about this account) and the deletion of spent links this account issued.
-- Not covered here: the nightly backups (they keep the data until they rotate out after 14 days)
-- and the server logs (rotated periodically).
\set ON_ERROR_STOP on
\set QUIET on
\pset pager off

\if :{?email}
\else
DO $$ BEGIN RAISE EXCEPTION 'pass the account email with -v email=<address>'; END $$;
\endif
\if :{?confirm}
\else
DO $$ BEGIN RAISE EXCEPTION 'pass the same email again with -v confirm=<address>'; END $$;
\endif

BEGIN;

-- psql variables are not expanded inside the DO body, so they reach it as transaction-local settings.
SELECT set_config('gdpr.email', :'email', true) AS gdpr_ignored_email,
       set_config('gdpr.confirm', :'confirm', true) AS gdpr_ignored_confirm \gset

DO $$
DECLARE
    v_email   text := lower(trim(current_setting('gdpr.email')));
    v_confirm text := lower(trim(current_setting('gdpr.confirm')));
    v_user    users%ROWTYPE;
    v_admins  bigint;
    v_n       bigint;
BEGIN
    IF v_email = '' OR v_confirm IS DISTINCT FROM v_email THEN
        RAISE EXCEPTION 'confirm does not match email: nothing was deleted';
    END IF;

    -- Lock the account, and every enabled admin, so the app cannot change them meanwhile.
    SELECT * INTO v_user FROM users WHERE email = v_email FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'no account has that email: nothing was deleted';
    END IF;

    IF v_user.role = 'ADMIN' AND v_user.enabled THEN
        PERFORM 1 FROM users WHERE role = 'ADMIN' AND enabled FOR UPDATE;
        SELECT count(*) INTO v_admins FROM users WHERE role = 'ADMIN' AND enabled;
        IF v_admins <= 1 THEN
            RAISE EXCEPTION 'this is the last enabled admin: refusing to delete it (nothing was deleted)';
        END IF;
    END IF;

    SELECT count(*) INTO v_n FROM account_token
    WHERE created_by = v_user.id AND (user_id IS NULL OR user_id <> v_user.id)
      AND used_at IS NULL AND revoked_at IS NULL AND expires_at > now();
    IF v_n > 0 THEN
        RAISE EXCEPTION '% link(s) issued by this account are still usable: revoke them in the admin pages first (nothing was deleted)', v_n;
    END IF;

    DELETE FROM transactions WHERE user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted transactions: %', v_n;

    DELETE FROM transaction_series WHERE user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted transaction_series: %', v_n;

    DELETE FROM category_budgets WHERE user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted category_budgets: %', v_n;

    DELETE FROM categories WHERE user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted categories: %', v_n;

    DELETE FROM user_ai_settings WHERE user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted user_ai_settings: %', v_n;

    DELETE FROM ingest_token WHERE user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted ingest_token: %', v_n;

    DELETE FROM persistent_logins WHERE username = v_user.email;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted persistent_logins: %', v_n;

    DELETE FROM account_token WHERE user_id = v_user.id OR created_by = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted account_token: %', v_n;

    DELETE FROM account_audit WHERE actor_user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted account_audit (actions by this account): %', v_n;

    UPDATE account_audit SET target_user_id = NULL WHERE target_user_id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'anonymised account_audit (actions on this account): %', v_n;

    DELETE FROM users WHERE id = v_user.id;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'deleted users: %', v_n;
END
$$;

COMMIT;
\echo 'Committed: the account and its data are deleted.'
