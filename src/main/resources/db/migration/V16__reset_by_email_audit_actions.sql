-- Password reset by email ("forgot password" on the sign-in page) adds two audited events:
-- RESET_REQUESTED (someone asked for a link for an existing account; no actor, the target is the account) and
-- RESET_EMAIL_SENT (the email carrying the link was handed to the provider). References only, as ever: the target is
-- the account's id, there is no detail, and no address, token or link is recorded.
-- The CHECK is dropped and re-created because neither H2 nor PostgreSQL can extend a CHECK in place (as in V12).
ALTER TABLE account_audit DROP CONSTRAINT ck_account_audit_action;
ALTER TABLE account_audit ADD CONSTRAINT ck_account_audit_action CHECK (action IN ('INVITATION_ISSUED',
  'INVITATION_REVOKED','RESET_ISSUED','RESET_REVOKED','USER_ENABLED','USER_DISABLED','INVITATION_USED',
  'RESET_USED','REQUEST_RECEIVED','INVITATION_SHARED','RESET_REQUESTED','RESET_EMAIL_SENT'));
