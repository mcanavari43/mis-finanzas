package com.misfinanzas.expensetracker.service;

/** A default currency outside {@link DefaultCurrency#CHOICES}; carries the message key the page shows. */
public class DefaultCurrencyRejectedException extends RuntimeException {

    private final String messageKey;

    public DefaultCurrencyRejectedException(String messageKey) {
        super(messageKey);
        this.messageKey = messageKey;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
