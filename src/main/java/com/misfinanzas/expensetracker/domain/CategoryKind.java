package com.misfinanzas.expensetracker.domain;

/**
 * Whether a {@link Category} is a fixed expense (rent, subscriptions) or a variable one. Stored by name; the
 * schema CHECK in V15 lists the allowed values.
 */
public enum CategoryKind {
    FIXED,
    VARIABLE
}
