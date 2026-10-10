package com.misfinanzas.expensetracker.extraction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Receipt scanning switched off: no key is read and no provider is called, so
 * every upload goes to manual entry. Used by the {@code demo} profile, which
 * has no cipher and never stores a key.
 */
public class ManualOnlyReceiptExtractionService implements ReceiptExtractionService {

    private static final Logger log = LoggerFactory.getLogger(ManualOnlyReceiptExtractionService.class);

    public ManualOnlyReceiptExtractionService(String reason) {
        log.info("Receipt extraction is disabled ({}); uploads fall back to manual entry", reason);
    }

    @Override
    public ExtractionResult extract(long userId, byte[] image, String mediaType) {
        return ExtractionResult.unreadable();
    }

    @Override
    public boolean hasKey(long userId) {
        return false;
    }

    @Override
    public boolean isDisabled() {
        return true;
    }
}
