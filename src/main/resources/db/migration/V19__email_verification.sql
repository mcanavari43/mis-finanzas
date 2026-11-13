-- Email verification for accounts created without an invitation (issue #183).
-- users.email_verified_at is NULL while the owner has not proven the address. Every account that exists today was
-- created by the admin bootstrap or through an invitation, both of which vouch for the address, so all of them are
-- backfilled as verified at their creation time.
ALTER TABLE users ADD COLUMN email_verified_at TIMESTAMP(6) WITH TIME ZONE;
UPDATE users SET email_verified_at = created_at;

-- The verification link is an account token like invitations and resets: single use, expiring, revocable, and only
-- its SHA-256 is stored. It always targets an account (user_id) and is created by that same account.
-- The CHECKs are dropped and re-created because neither H2 nor PostgreSQL can extend a CHECK in place (as in V16).
ALTER TABLE account_token DROP CONSTRAINT ck_account_token_purpose;
ALTER TABLE account_token ADD CONSTRAINT ck_account_token_purpose
    CHECK (purpose IN ('INVITATION', 'PASSWORD_RESET', 'EMAIL_VERIFICATION'));
ALTER TABLE account_token DROP CONSTRAINT ck_account_token_target;
ALTER TABLE account_token ADD CONSTRAINT ck_account_token_target CHECK (
    (purpose = 'INVITATION' AND user_id IS NULL)
    OR (purpose IN ('PASSWORD_RESET', 'EMAIL_VERIFICATION') AND user_id IS NOT NULL));
