-- GDPR access and portability: everything stored about ONE account, as a single JSON document.
-- See docs/machete-operaciones.md, "Pedidos de privacidad (RGPD)". Usually run through
-- ops/gdpr/export-user.sh; by hand:
--
--   docker exec -i mis-finanzas-prod-db sh -c \
--     'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc -v email=person@example.org' \
--     < ops/gdpr/export-user.sql > export.json
--
-- Read-only (READ ONLY transaction). Prints only the JSON on stdout. An unknown email fails with
-- an error on stderr and a non-zero exit code (3), and prints nothing on stdout.
--
-- Never exported: the password hash, the encrypted AI key, token hashes (reset links and ingest tokens) and remember-me
-- series/tokens (credentials, not information about the person), and other users' data
-- (in audit entries about the account only the action and its time are kept, not which administrator
-- performed it; the entries the person caused themselves also carry their reference, an id and a code such as invitation:12, never a name).
\set ON_ERROR_STOP on
\set QUIET on
\pset tuples_only on
\pset format unaligned
\pset pager off

\if :{?email}
\else
DO $$ BEGIN RAISE EXCEPTION 'pass the account email with -v email=<address>'; END $$;
\endif

BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;

SELECT EXISTS (SELECT 1 FROM users WHERE email = lower(trim(:'email'))) AS gdpr_user_found \gset
\if :gdpr_user_found
\else
DO $$ BEGIN RAISE EXCEPTION 'no account has that email (emails are stored trimmed and lower-cased)'; END $$;
\endif

WITH target AS (
    SELECT * FROM users WHERE email = lower(trim(:'email'))
)
SELECT json_build_object(
    'format', 'mis-finanzas-gdpr-export/1',
    'exported_at', now(),
    'account', (
        SELECT json_build_object(
            'email', t.email,
            'role', t.role,
            'enabled', t.enabled,
            'created_at', t.created_at,
            'last_login_at', t.last_login_at,
            'tone', t.tone,
            'password_reset_by_admin_at', t.password_reset_by_admin_at)
        FROM target t),
    'categories', COALESCE((
        SELECT json_agg(json_build_object(
                   'id', c.id,
                   'name', c.display_name) ORDER BY c.id)
        FROM categories c JOIN target t ON c.user_id = t.id), '[]'::json),
    'transactions', COALESCE((
        SELECT json_agg(json_build_object(
                   'id', x.id,
                   'type', x.type,
                   'date', x.date,
                   'amount', x.amount,
                   'currency', x.currency,
                   'concept', x.concept,
                   'category_id', x.category_id,
                   'category', c.display_name,
                   -- An installment of an expense paid in installments: its series and 1-based position.
                   'series_id', x.series_id,
                   'installment_number', x.installment_number,
                   -- How it got in (MANUAL or INGEST), whether it still waits for review, and the client's
                   -- idempotency key (null for manual entries).
                   'source', x.source,
                   'needs_review', x.needs_review,
                   'ingest_key', x.ingest_key,
                   'created_at', x.created_at,
                   'updated_at', x.updated_at) ORDER BY x.date, x.id)
        FROM transactions x
        JOIN target t ON x.user_id = t.id
        LEFT JOIN categories c ON c.id = x.category_id AND c.user_id = x.user_id), '[]'::json),
    -- Expenses paid in installments, as entered: the total, the number of installments and the date of the
    -- first one. The installments themselves are in transactions (series_id).
    'transaction_series', COALESCE((
        SELECT json_agg(json_build_object(
                   'id', s.id,
                   'kind', s.kind,
                   'total_amount', s.total_amount,
                   'installment_count', s.installment_count,
                   'start_date', s.start_date,
                   'created_at', s.created_at) ORDER BY s.id)
        FROM transaction_series s JOIN target t ON s.user_id = t.id), '[]'::json),
    'category_budgets', COALESCE((
        SELECT json_agg(json_build_object(
                   'category_id', b.category_id,
                   'category', c.display_name,
                   'currency', b.currency,
                   -- A budget is a version that applies from effective_from (the first day of a month) until
                   -- the next one. monthly_limit is null and no_budget true for "no budget from that month".
                   'effective_from', b.effective_from,
                   'monthly_limit', b.monthly_limit,
                   'no_budget', b.monthly_limit IS NULL) ORDER BY b.category_id, b.currency, b.effective_from)
        FROM category_budgets b
        JOIN target t ON b.user_id = t.id
        JOIN categories c ON c.id = b.category_id AND c.user_id = b.user_id), '[]'::json),
    -- The key itself is stored only encrypted and is never exported; key_hint is its last 4 characters.
    'ai_settings', (
        SELECT json_build_object(
            'provider', s.provider,
            'key_last_4', s.key_hint,
            'updated_at', s.updated_at)
        FROM user_ai_settings s JOIN target t ON s.user_id = t.id),
    -- "Keep me signed in" devices: only when each was last used, never the series or token.
    'remember_me_logins', COALESCE((
        SELECT json_agg(json_build_object('last_used', p.last_used) ORDER BY p.last_used)
        FROM persistent_logins p JOIN target t ON p.username = t.email), '[]'::json),
    -- Automatic-expense tokens, revoked ones included: when each was created and last used, never the hash.
    'ingest_tokens', COALESCE((
        SELECT json_agg(json_build_object(
                   'label', i.label,
                   'lang', i.lang,
                   'zone_id', i.zone_id,
                   'created_at', i.created_at,
                   'last_used_at', i.last_used_at,
                   'revoked_at', i.revoked_at) ORDER BY i.created_at, i.id)
        FROM ingest_token i JOIN target t ON i.user_id = t.id), '[]'::json),
    -- Password reset links issued for this account: dates only, never the token hash.
    'password_reset_links', COALESCE((
        SELECT json_agg(json_build_object(
                   'created_at', k.created_at,
                   'expires_at', k.expires_at,
                   'used_at', k.used_at,
                   'revoked_at', k.revoked_at) ORDER BY k.created_at)
        FROM account_token k JOIN target t ON k.user_id = t.id), '[]'::json),
    -- Activity entries about this account: what administrators did to it (what and when, not which
    -- administrator) and what the person did themselves (registering with an invitation, using a reset
    -- link; as_actor is true and the reference in detail is included: ids only, names are not stored in the log).
    'account_audit', COALESCE((
        SELECT json_agg(json_build_object(
                   'action', a.action,
                   'created_at', a.created_at,
                   'as_actor', a.actor_user_id = t.id,
                   'detail', CASE WHEN a.actor_user_id = t.id THEN a.detail END) ORDER BY a.created_at, a.id)
        FROM account_audit a JOIN target t ON a.target_user_id = t.id OR a.actor_user_id = t.id), '[]'::json)
);

COMMIT;
