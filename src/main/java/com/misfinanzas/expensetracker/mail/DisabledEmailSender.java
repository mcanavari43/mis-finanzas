package com.misfinanzas.expensetracker.mail;

import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;

/** Used when no mail server is configured (local runs, tests, CI): sends nothing and never fails. */
public class DisabledEmailSender implements EmailSender {

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public void send(OutboundEmail email) {
        // Nothing to do. The message is dropped unseen: it may carry a reset link, which must never be logged.
    }
}
