package com.misfinanzas.expensetracker.extraction;

import java.util.List;

/**
 * Port for receipt-photo-to-expense-fields vision extraction.
 *
 * <p>Domain, service, and web layers depend only on this interface and on
 * {@link ExtractionResult} — never on a concrete vision provider. The v1
 * concrete adapter is {@link ClaudeReceiptExtractor}; swapping providers
 * later means adding a new adapter behind this port, with zero ripple.
 */
public interface ReceiptExtractor {

    /**
     * @param image raw bytes of the uploaded receipt photo
     * @param knownCategories existing category display names, passed so the
     *                        provider can prefer reusing one of them instead
     *                        of suggesting a near-duplicate free-form name
     * @return the extracted fields, or {@link ExtractionResult#unreadable()}
     *         (never an exception) when the photo could not be read or the
     *         extraction confidence was too low
     */
    ExtractionResult extract(byte[] image, List<String> knownCategories);
}
