package com.misfinanzas.expensetracker.service;

import java.util.Objects;

/** An email ready to hand to the provider: the same message as plain text and as HTML (sent as alternatives). */
public record OutboundEmail(String to, String subject, String text, String html) {

    public OutboundEmail {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(html, "html");
    }

    /** No field values: the address is personal data and the body may carry a reset link. */
    @Override
    public String toString() {
        return "OutboundEmail{}";
    }
}
