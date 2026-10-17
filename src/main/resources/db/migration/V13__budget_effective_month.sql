-- Budgets become versioned by month. Until now a category had ONE limit per currency, so editing the budget
-- "for November" silently changed every past month too.
--
-- 1. effective_from: the first day of the month a limit starts to apply. A limit applies from that month until
--    the next row of the same (user, category, currency) with a later effective_from. The CHECK keeps it on
--    the first day of a month.
-- 2. Existing rows are backfilled with 1900-01-01, the earliest month the app accepts (PeriodResolver.MIN_YEAR),
--    so they keep applying to every past month exactly as before: no month changes its limit because of this
--    migration.
-- 3. monthly_limit may be NULL: a row with no limit is a tombstone, "no budget from this month on". When present
--    the limit is still positive.
-- 4. The unique key now includes effective_from, so a pair can hold one row per month it changed in. The index
--    serves the lookup "the user's budgets of a currency up to a month".
ALTER TABLE category_budgets ADD COLUMN effective_from DATE;
UPDATE category_budgets SET effective_from = DATE '1900-01-01';
ALTER TABLE category_budgets ALTER COLUMN effective_from SET NOT NULL;
ALTER TABLE category_budgets ADD CONSTRAINT ck_category_budgets_month_start
    CHECK (EXTRACT(DAY FROM effective_from) = 1);

ALTER TABLE category_budgets ALTER COLUMN monthly_limit DROP NOT NULL;
ALTER TABLE category_budgets DROP CONSTRAINT ck_category_budgets_positive_limit;
ALTER TABLE category_budgets ADD CONSTRAINT ck_category_budgets_positive_limit
    CHECK (monthly_limit IS NULL OR monthly_limit > 0);

ALTER TABLE category_budgets DROP CONSTRAINT uk_category_budgets_user_category_currency;
ALTER TABLE category_budgets ADD CONSTRAINT uk_category_budgets_user_category_currency_month
    UNIQUE (user_id, category_id, currency, effective_from);

DROP INDEX ix_category_budgets_user_currency;
CREATE INDEX ix_category_budgets_user_currency_month ON category_budgets (user_id, currency, effective_from);
