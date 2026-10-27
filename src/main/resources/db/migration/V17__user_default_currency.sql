-- Per-user default currency for new movements and for the dashboard when a month has no rows (issue #147).
-- NULL means "automatic": the application derives it from the viewer's time zone (ARS in Argentina, else EUR).
-- No CHECK on the code: the settings page validates it against its curated list, and widening that list must not
-- need a migration.
ALTER TABLE users ADD COLUMN default_currency VARCHAR(3);
