-- The channel a visitor chose to be answered through: the /contacto form now asks WhatsApp or email and
-- validates the matching address, so "contact" holds a normalized phone number or email address.
-- Rows sent before the choice existed keep contact_channel NULL: their contact is free text and the admin
-- page still detects a phone or email in it. A backfill would need a guess in SQL on text that is often
-- just the word "WhatsApp", so NULL ("unknown") is the honest value.
ALTER TABLE contact_request ADD COLUMN contact_channel VARCHAR(10);
ALTER TABLE contact_request ADD CONSTRAINT ck_contact_request_channel
  CHECK (contact_channel IN ('WHATSAPP','EMAIL'));
