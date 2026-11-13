package com.misfinanzas.expensetracker.domain;

/** What an account token authorizes. */
public enum TokenPurpose {
    INVITATION,
    PASSWORD_RESET,
    /** Proves that the owner of an account controls its email address (issue #183). */
    EMAIL_VERIFICATION
}
