package com.misfinanzas.expensetracker.extraction;

/**
 * What the web layer uses to read a receipt on behalf of a signed-in user.
 * Which provider and which API key to use is decided by the implementation:
 * the key is the user's own, never a shared one.
 */
public interface ReceiptExtractionService {

    /**
     * Reads the receipt with the user's own provider key.
     *
     * @param mediaType a type already verified against the bytes ({@link MediaTypeSniffer})
     * @return the extracted fields, or {@link ExtractionResult#unreadable()} (never an
     *         exception) when the user has no usable key or the photo could not be read
     */
    ExtractionResult extract(long userId, byte[] image, String mediaType);

    /** True when the user has saved a provider key, so scanning can work for them. */
    boolean hasKey(long userId);

    /** True when receipts are never read (the public demo); the UI then offers manual entry only. */
    boolean isDisabled();
}
