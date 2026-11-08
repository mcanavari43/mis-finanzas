package com.misfinanzas.expensetracker.service;

/** An ingest-token request the service refuses (bad label, limit reached, unknown token); carries the message key. */
public class IngestTokenRejectedException extends RuntimeException {

    private final String messageKey;

    public IngestTokenRejectedException(String messageKey) {
        super(messageKey);
        this.messageKey = messageKey;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
