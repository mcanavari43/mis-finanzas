-- The Activity list learns more than admin clicks.
--
-- 1. detail: a short reference that says "about which row": request:<id> (a contact request),
--    invitation:<id> or invitation:<id>:<CHANNEL> (an invitation, and how it was shared). References only, never a
--    copy of a name or a note: the Activity page reads those from the live rows, so deleting a request or an
--    account also removes the name from Activity. Never a token, a link or a password.
-- 2. actor_user_id may be NULL: a contact request is sent by a visitor with no account. The foreign key stays,
--    so a non-NULL actor must still be a real user. For the new "used" events the actor is the person who acted
--    (the new account that redeemed an invitation, the user whose reset link was used).
-- 3. Four new actions: INVITATION_USED, RESET_USED, REQUEST_RECEIVED and INVITATION_SHARED. The CHECK is
--    dropped and re-created because neither H2 nor PostgreSQL can extend a CHECK in place.
ALTER TABLE account_audit ADD COLUMN detail VARCHAR(200);
ALTER TABLE account_audit ALTER COLUMN actor_user_id DROP NOT NULL;
ALTER TABLE account_audit DROP CONSTRAINT ck_account_audit_action;
ALTER TABLE account_audit ADD CONSTRAINT ck_account_audit_action CHECK (action IN ('INVITATION_ISSUED',
  'INVITATION_REVOKED','RESET_ISSUED','RESET_REVOKED','USER_ENABLED','USER_DISABLED','INVITATION_USED',
  'RESET_USED','REQUEST_RECEIVED','INVITATION_SHARED'));
