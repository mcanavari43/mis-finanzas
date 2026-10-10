package com.misfinanzas.expensetracker.service;

/**
 * A registration the visitor can fix or must give up on. It names the form
 * field it concerns ({@code token}, {@code email} or {@code password}) and the
 * message-bundle key to show, and never carries the submitted password or token.
 */
public class RegistrationRejectedException extends RuntimeException {

    private final String field;
    private final String messageKey;

    public RegistrationRejectedException(String field, String messageKey) {
        super(field + ": " + messageKey);
        this.field = field;
        this.messageKey = messageKey;
    }

    public String getField() {
        return field;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
