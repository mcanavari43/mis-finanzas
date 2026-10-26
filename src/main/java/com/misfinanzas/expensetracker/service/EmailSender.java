package com.misfinanzas.expensetracker.service;

/**
 * Port for outgoing email. The application decides what to say and to whom; an adapter (SMTP, or a no-op when no
 * mail server is configured) decides how it travels.
 */
public interface EmailSender {

    /** False when no mail server is configured: callers should not prepare a message nobody would receive. */
    boolean enabled();

    /**
     * Hands the message to the provider.
     *
     * @throws EmailDeliveryException when the provider did not accept it
     */
    void send(OutboundEmail email);
}
