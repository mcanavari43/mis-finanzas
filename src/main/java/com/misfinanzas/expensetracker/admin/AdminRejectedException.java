package com.misfinanzas.expensetracker.admin;

/**
 * An admin action the rules forbid (the last enabled admin, a reset link for an admin). It carries
 * the message-bundle key to show the admin and nothing else.
 */
public class AdminRejectedException extends RuntimeException {

    private final String messageKey;

    public AdminRejectedException(String messageKey) {
        super(messageKey);
        this.messageKey = messageKey;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
