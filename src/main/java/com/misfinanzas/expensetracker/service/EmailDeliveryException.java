package com.misfinanzas.expensetracker.service;

/** The provider did not accept a message. Carries no recipient, text or cause: provider errors echo both. */
public class EmailDeliveryException extends RuntimeException {

    public EmailDeliveryException() {
        super("The email provider did not accept the message");
    }
}
