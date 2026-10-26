package com.misfinanzas.expensetracker.service;

import java.util.Objects;

/** A plain-text email ready to hand to the provider. */
public record OutboundEmail(String to, String subject, String text) {

    public OutboundEmail {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(text, "text");
    }

    /** No field values: the address is personal data and the text may carry a reset link. */
    @Override
    public String toString() {
        return "OutboundEmail{}";
    }
}
