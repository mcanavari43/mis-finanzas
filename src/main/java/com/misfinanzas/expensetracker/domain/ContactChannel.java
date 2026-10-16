package com.misfinanzas.expensetracker.domain;

/**
 * The one way a visitor of the "Quiero usarla" form chose to be answered. Stored by name (VARCHAR guarded by
 * {@code ck_contact_request_channel}), so renaming a constant needs a migration. Requests sent before the
 * choice existed have no channel at all.
 */
public enum ContactChannel {
    WHATSAPP,
    EMAIL
}
