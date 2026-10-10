package com.misfinanzas.expensetracker.service;

/**
 * An AI-settings change the user can fix. It carries the message-bundle key to
 * show next to the form and never the submitted key.
 */
public class AiSettingsRejectedException extends RuntimeException {

    private final String messageKey;

    public AiSettingsRejectedException(String messageKey) {
        super(messageKey);
        this.messageKey = messageKey;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
