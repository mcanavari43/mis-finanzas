package com.misfinanzas.expensetracker.service;

import java.time.LocalDate;

/**
 * A validated ingest request, as the service sees it: the parsed amount, the {@code currency} field as sent (null
 * when absent), the trimmed merchant, the date (null for "today in the token's zone"), the trimmed note (null when
 * absent) and the idempotency key (null when none).
 */
public record IngestExpense(ParsedAmount amount, String currency, String merchant, LocalDate date, String note,
                            String idempotencyKey) {

    /** The width of {@code transactions.concept}. */
    public static final int MAX_CONCEPT_LENGTH = 255;

    private static final String SEPARATOR = " - ";

    /**
     * The stored description: the merchant, then {@code " - "} and the note when there is room. The merchant is
     * never cut; the note is cut, at a code-point boundary, to what remains of the column, and dropped with its
     * separator when nothing fits.
     */
    public String concept() {
        if (note == null || note.isEmpty()) {
            return merchant;
        }
        int room = MAX_CONCEPT_LENGTH - merchant.length() - SEPARATOR.length();
        if (room <= 0) {
            return merchant;
        }
        int end = Math.min(room, note.length());
        if (end < note.length() && Character.isHighSurrogate(note.charAt(end - 1))) {
            end--;
        }
        return end == 0 ? merchant : merchant + SEPARATOR + note.substring(0, end);
    }
}
