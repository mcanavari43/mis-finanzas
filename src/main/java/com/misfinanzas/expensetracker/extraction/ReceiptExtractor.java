package com.misfinanzas.expensetracker.extraction;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Port for receipt-photo-to-expense-fields vision extraction.
 *
 * <p>Domain, service, and web layers depend only on this interface and on
 * {@link ExtractionResult} — never on a concrete vision provider. The
 * adapters are {@link GeminiReceiptExtractor} (default) and
 * {@link ClaudeReceiptExtractor}, selected by {@code receipt.extractor.provider}.
 */
public interface ReceiptExtractor {

    /**
     * Image formats accepted by the port (the vision API rejects anything
     * else). The upload form validates against this same set.
     */
    Set<String> SUPPORTED_MEDIA_TYPES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");

    /**
     * Lower-cases a {@code Content-Type} value and drops any parameters
     * (e.g. {@code "image/PNG; charset=x"} becomes {@code "image/png"}).
     * Returns {@code null} for a {@code null} input.
     */
    static String normalizeMediaType(String contentType) {
        if (contentType == null) {
            return null;
        }
        int separator = contentType.indexOf(';');
        String bare = separator >= 0 ? contentType.substring(0, separator) : contentType;
        return bare.trim().toLowerCase(Locale.ROOT);
    }

    static boolean isSupportedMediaType(String contentType) {
        return SUPPORTED_MEDIA_TYPES.contains(normalizeMediaType(contentType));
    }

    /**
     * @param image raw bytes of the uploaded receipt photo
     * @param mediaType the upload's content type; must be one of
     *                  {@link #SUPPORTED_MEDIA_TYPES}, otherwise the result is
     *                  {@link ExtractionResult#unreadable()}
     * @param knownCategories existing category display names, passed so the
     *                        provider can prefer reusing one of them instead
     *                        of suggesting a near-duplicate free-form name
     * @return the extracted fields, or {@link ExtractionResult#unreadable()}
     *         (never an exception) when the photo could not be read or the
     *         extraction confidence was too low
     */
    ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories);

    /**
     * True when receipts are never read (e.g. in the public demo); the UI then
     * offers manual entry instead of receipt scanning. Phrased negatively so
     * the default, and test doubles, mean "enabled".
     */
    default boolean isDisabled() {
        return false;
    }
}
