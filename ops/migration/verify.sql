-- Read-only checks to run in PostgreSQL after the import, as a second opinion on
-- the importer's own verification (docs/runbook-h2-to-postgres.md, step 8):
--
--   docker exec -i mis-finanzas-prod-db sh -c \
--     'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc' < ops/migration/verify.sql
--
-- Compare the counts and sums with what the importer printed and with the old
-- instance's dashboard. The three "must be 0" queries must return 0.

\echo '== row counts per table and owner =='
SELECT u.email, 'categories' AS table_name, COUNT(*) AS rows FROM categories c JOIN users u ON u.id = c.user_id GROUP BY u.email
UNION ALL
SELECT u.email, 'transactions', COUNT(*) FROM transactions t JOIN users u ON u.id = t.user_id GROUP BY u.email
UNION ALL
SELECT u.email, 'category_budgets', COUNT(*) FROM category_budgets b JOIN users u ON u.id = b.user_id GROUP BY u.email
UNION ALL
SELECT u.email, 'transaction_series', COUNT(*) FROM transaction_series s JOIN users u ON u.id = s.user_id GROUP BY u.email
ORDER BY 1, 2;

\echo '== transaction totals by type and currency =='
SELECT type, currency, COUNT(*) AS rows, SUM(amount) AS total FROM transactions GROUP BY type, currency ORDER BY type, currency;

\echo '== budget versions by currency (rows without a limit are "no budget from that month" markers) =='
SELECT currency, COUNT(*) AS rows, COUNT(monthly_limit) AS with_limit, COALESCE(SUM(monthly_limit), 0) AS total
FROM category_budgets GROUP BY currency ORDER BY currency;

\echo '== highest id and the next value each sequence hands out (next_id must be higher) =='
SELECT 'categories' AS table_name, (SELECT MAX(id) FROM categories) AS max_id,
       (SELECT last_value + CASE WHEN is_called THEN 1 ELSE 0 END FROM categories_id_seq) AS next_id
UNION ALL
SELECT 'transactions', (SELECT MAX(id) FROM transactions),
       (SELECT last_value + CASE WHEN is_called THEN 1 ELSE 0 END FROM transactions_id_seq)
UNION ALL
SELECT 'category_budgets', (SELECT MAX(id) FROM category_budgets),
       (SELECT last_value + CASE WHEN is_called THEN 1 ELSE 0 END FROM category_budgets_id_seq)
UNION ALL
SELECT 'transaction_series', (SELECT MAX(id) FROM transaction_series),
       (SELECT last_value + CASE WHEN is_called THEN 1 ELSE 0 END FROM transaction_series_id_seq);

\echo '== must be 0: transactions pointing at a category of another owner =='
SELECT COUNT(*) AS cross_owner_references FROM transactions t JOIN categories c ON c.id = t.category_id AND c.user_id <> t.user_id;

\echo '== must be 0: installments pointing at a series of another owner =='
SELECT COUNT(*) AS cross_owner_series FROM transactions t JOIN transaction_series s ON s.id = t.series_id AND s.user_id <> t.user_id;

\echo '== must be 0: rows without an owner =='
SELECT (SELECT COUNT(*) FROM categories WHERE user_id IS NULL)
     + (SELECT COUNT(*) FROM transactions WHERE user_id IS NULL)
     + (SELECT COUNT(*) FROM category_budgets WHERE user_id IS NULL)
     + (SELECT COUNT(*) FROM transaction_series WHERE user_id IS NULL) AS unowned_rows;
