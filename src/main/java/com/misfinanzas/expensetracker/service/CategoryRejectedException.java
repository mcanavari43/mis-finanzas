package com.misfinanzas.expensetracker.service;

/**
 * A category change the user can fix (blank or duplicate name, a merge into itself, deleting a category that
 * still has transactions). Carries a message key and at most one argument (usually a category name) so the
 * page can explain it in the user's language.
 */
public class CategoryRejectedException extends RuntimeException {

    private final String messageKey;
    private final String argument;

    public CategoryRejectedException(String messageKey, String argument) {
        super(messageKey);
        this.messageKey = messageKey;
        this.argument = argument;
    }

    public String getMessageKey() {
        return messageKey;
    }

    public String getArgument() {
        return argument;
    }
}
