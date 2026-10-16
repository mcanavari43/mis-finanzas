-- Two changes to the "Quiero usarla" answers.
--
-- 1. The channel a visitor chose to be answered through: the /contacto form now asks WhatsApp or email and
--    validates the matching address, so "contact" holds a normalized phone number or email address.
--    Rows sent before the choice existed keep contact_channel NULL: their contact is free text and the admin
--    page still detects a phone or email in it. A backfill would need a guess in SQL on text that is often
--    just the word "WhatsApp", so NULL ("unknown") is the honest value.
-- 2. "How do you track your spending today?" allows several answers. current_methods holds the ticked
--    options as comma-separated ContactMethod names in enum order (checked by the application, not by a
--    CHECK, which would need a regex that is not portable between H2 and PostgreSQL). Every existing row is
--    backfilled from current_method (one answer is a list of one), then the old column and its CHECK go.
ALTER TABLE contact_request ADD COLUMN contact_channel VARCHAR(10);
ALTER TABLE contact_request ADD CONSTRAINT ck_contact_request_channel
  CHECK (contact_channel IN ('WHATSAPP','EMAIL'));

ALTER TABLE contact_request ADD COLUMN current_methods VARCHAR(100);
UPDATE contact_request SET current_methods = current_method;
ALTER TABLE contact_request ALTER COLUMN current_methods SET NOT NULL;
ALTER TABLE contact_request DROP CONSTRAINT ck_contact_request_method;
ALTER TABLE contact_request DROP COLUMN current_method;
