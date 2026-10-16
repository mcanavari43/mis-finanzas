package com.misfinanzas.expensetracker.domain;

/**
 * How a visitor of the "Quiero usarla" form keeps track of their spending today. Stored by name
 * (VARCHAR guarded by {@code ck_contact_request_method}), so renaming a constant needs a migration.
 */
public enum ContactMethod {
    NONE,
    SPREADSHEET,
    BANK_APP,
    OTHER_APP,
    PAPER
}
