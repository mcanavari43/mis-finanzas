package com.misfinanzas.expensetracker.domain;

/**
 * How a transaction got into the ledger: typed by the user, or posted by their phone
 * automation through the ingest endpoint (V18).
 */
public enum TransactionSource {
    MANUAL,
    INGEST
}
