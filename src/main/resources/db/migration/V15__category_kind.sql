-- Every category is a FIXED (rent, subscriptions) or a VARIABLE expense (issue #29); the dashboard splits the
-- period's spending by it. Nothing is classified automatically: existing and new categories start VARIABLE and
-- the user changes the kind on the Customize page. The DEFAULT also covers raw SQL inserts (bootstrap, imports).

ALTER TABLE categories ADD COLUMN kind VARCHAR(16) DEFAULT 'VARIABLE' NOT NULL;
ALTER TABLE categories ADD CONSTRAINT ck_categories_kind CHECK (kind IN ('FIXED', 'VARIABLE'));
