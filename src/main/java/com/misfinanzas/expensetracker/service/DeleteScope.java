package com.misfinanzas.expensetracker.service;

/**
 * What deleting an installment removes. For a transaction outside any series both scopes delete just that row.
 */
public enum DeleteScope {
    /** Only the chosen transaction. */
    ONLY_THIS,
    /** The chosen installment and every later installment of its series. */
    THIS_AND_FOLLOWING
}
