package com.misfinanzas.expensetracker.domain;

/** The account events that are written to the audit trail. */
public enum AuditAction {
    INVITATION_ISSUED,
    INVITATION_REVOKED,
    RESET_ISSUED,
    RESET_REVOKED,
    USER_ENABLED,
    USER_DISABLED,
    /** A registration redeemed an invitation; the actor is the new user, the detail points to the invitation. */
    INVITATION_USED,
    /** A reset link was used; the actor is the user whose password it changed. */
    RESET_USED,
    /** A contact request arrived; no actor (a visitor), the detail points to the request. */
    REQUEST_RECEIVED,
    /** The admin shared an invitation; the detail points to the invitation and holds the channel. */
    INVITATION_SHARED;

    /** True when an administrator performs the action; false for events caused by the person it is about. */
    public boolean byAdmin() {
        return switch (this) {
            case INVITATION_USED, RESET_USED, REQUEST_RECEIVED -> false;
            default -> true;
        };
    }
}
