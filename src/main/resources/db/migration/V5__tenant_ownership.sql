-- Tenant ownership: every financial row belongs to one user, and the database
-- (not only the application) rejects a row that points at another user's
-- category. Existing rows are handed to the owner, the lowest-id ENABLED admin, which the
-- OwnerBootstrapMigrationStrategy creates BEFORE this migration runs. When rows
-- exist but there is no enabled admin, SET NOT NULL below fails loudly (the strategy
-- checks first, so the schema is never left half-migrated on H2).

ALTER TABLE categories ADD COLUMN user_id BIGINT;
ALTER TABLE transactions ADD COLUMN user_id BIGINT;
ALTER TABLE category_budgets ADD COLUMN user_id BIGINT;

UPDATE categories SET user_id = (SELECT MIN(id) FROM users WHERE role = 'ADMIN' AND enabled = TRUE) WHERE user_id IS NULL;
UPDATE transactions SET user_id = (SELECT MIN(id) FROM users WHERE role = 'ADMIN' AND enabled = TRUE) WHERE user_id IS NULL;
UPDATE category_budgets SET user_id = (SELECT MIN(id) FROM users WHERE role = 'ADMIN' AND enabled = TRUE) WHERE user_id IS NULL;

ALTER TABLE categories ALTER COLUMN user_id SET NOT NULL;
ALTER TABLE transactions ALTER COLUMN user_id SET NOT NULL;
ALTER TABLE category_budgets ALTER COLUMN user_id SET NOT NULL;

-- Category names are unique per user, not globally.
ALTER TABLE categories DROP CONSTRAINT uk_categories_normalized_key;
ALTER TABLE categories ADD CONSTRAINT uk_categories_user_key UNIQUE (user_id, normalized_key);
ALTER TABLE categories ADD CONSTRAINT uk_categories_id_user UNIQUE (id, user_id);
ALTER TABLE categories ADD CONSTRAINT fk_categories_user FOREIGN KEY (user_id) REFERENCES users (id);

-- Composite FKs: a transaction or budget can only reference a category of the
-- same user. A NULL category (INCOME) skips the check (MATCH SIMPLE).
ALTER TABLE transactions DROP CONSTRAINT fk_transactions_category;
ALTER TABLE transactions ADD CONSTRAINT fk_transactions_category_owner
    FOREIGN KEY (category_id, user_id) REFERENCES categories (id, user_id);
ALTER TABLE transactions ADD CONSTRAINT fk_transactions_user FOREIGN KEY (user_id) REFERENCES users (id);

ALTER TABLE category_budgets DROP CONSTRAINT fk_category_budgets_category;
ALTER TABLE category_budgets DROP CONSTRAINT uk_category_budgets_category_currency;
ALTER TABLE category_budgets ADD CONSTRAINT fk_category_budgets_category_owner
    FOREIGN KEY (category_id, user_id) REFERENCES categories (id, user_id);
ALTER TABLE category_budgets ADD CONSTRAINT fk_category_budgets_user FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE category_budgets ADD CONSTRAINT uk_category_budgets_user_category_currency
    UNIQUE (user_id, category_id, currency);

CREATE INDEX ix_transactions_user_date ON transactions (user_id, date);
CREATE INDEX ix_category_budgets_user_currency ON category_budgets (user_id, currency);

-- Per-user insights tone (read by the tone resolver in the next slice).
ALTER TABLE users ADD COLUMN tone VARCHAR(16) DEFAULT 'normal' NOT NULL;
ALTER TABLE users ADD CONSTRAINT ck_users_tone CHECK (tone IN ('passive', 'normal', 'angry'));
