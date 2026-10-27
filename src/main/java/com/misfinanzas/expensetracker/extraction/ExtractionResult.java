package com.misfinanzas.expensetracker.extraction;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Structured outcome of a receipt-vision extraction attempt.
 *
 * <p>{@code readable} is {@code false} when the photo could not be read
 * or the extraction confidence was too low to trust the fields (spec:
 * "Extraction Failure Fallback"). This is never surfaced as an exception —
 * only a signal for the caller to route to an empty manual-entry
 * confirmation screen instead of a pre-filled one.
 *
 * <p>Any field the model could not read is {@code null}, {@code currency} included: the caller supplies the
 * user's default currency then, since only the web layer knows it.
 */
public record ExtractionResult(
        String merchant,
        BigDecimal total,
        LocalDate date,
        String category,
        String currency,
        double confidence,
        boolean readable) {

    /**
     * The result for an unreadable photo or a confidence too low to trust.
     * All fields are empty; the caller must render an empty confirmation form.
     */
    public static ExtractionResult unreadable() {
        return new ExtractionResult(null, null, null, null, null, 0.0, false);
    }
}
