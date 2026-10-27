package com.misfinanzas.expensetracker.service;

import java.util.List;
import java.util.Objects;

/**
 * What an email says, before it is laid out: a greeting, a message, an optional call-to-action (a label and the
 * link behind it) and secondary lines. {@link EmailComposer} turns it into the plain-text and HTML parts.
 */
public record EmailContent(String subject, String greeting, String message, String ctaLabel, String ctaUrl,
                           List<String> notes) {

    public EmailContent {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(greeting, "greeting");
        Objects.requireNonNull(message, "message");
        if ((ctaLabel == null) != (ctaUrl == null)) {
            throw new IllegalArgumentException("A button needs both its label and its link");
        }
        notes = List.copyOf(notes);
    }

    boolean hasButton() {
        return ctaUrl != null;
    }

    /** No field values: the link may carry a token and the text is addressed to a person. */
    @Override
    public String toString() {
        return "EmailContent{}";
    }
}
