package com.misfinanzas.expensetracker.domain;

/** The admin account actions that are written to the audit trail. */
public enum AuditAction {
    INVITATION_ISSUED,
    INVITATION_REVOKED,
    RESET_ISSUED,
    RESET_REVOKED,
    USER_ENABLED,
    USER_DISABLED
}
