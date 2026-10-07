-- Rows saved before the form normalized currency could hold lowercase or
-- padded codes (e.g. "eur"), which the dashboard's currency-scoped queries
-- would treat as a separate currency.
UPDATE transactions SET currency = UPPER(TRIM(currency));
