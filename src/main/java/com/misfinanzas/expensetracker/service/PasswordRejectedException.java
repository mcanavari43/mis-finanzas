package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.security.PasswordPolicy;

/**
 * A password change or reset the user can fix, or must give up on. It names the form field it
 * concerns ({@code currentPassword}, {@code newPassword}, {@code token} or {@code throttle}) and
 * the message-bundle key to show, and never carries a password or a token.
 */
public class PasswordRejectedException extends RuntimeException {

    private final String field;
    private final String messageKey;

    public PasswordRejectedException(String field, String messageKey) {
        super(field + ": " + messageKey);
        this.field = field;
        this.messageKey = messageKey;
    }

    /** The rejection for a policy violation; the texts are shared with the registration page. */
    public static PasswordRejectedException of(PasswordPolicy.Violation violation) {
        String key = switch (violation) {
            case TOO_SHORT -> "register.password.tooShort";
            case TOO_LONG, TOO_MANY_BYTES -> "register.password.tooLong";
            case EQUALS_EMAIL -> "register.password.equalsEmail";
            case COMMON -> "register.password.common";
        };
        return new PasswordRejectedException("newPassword", key);
    }

    public String getField() {
        return field;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
