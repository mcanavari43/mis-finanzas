package com.misfinanzas.expensetracker.extraction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Receipt extraction switched off: never calls any vision API (so no key is
 * ever used) and every upload goes to manual entry. Always used under the
 * {@code demo} profile, whatever keys or provider the environment sets, and
 * available elsewhere as {@code receipt.extractor.provider=disabled}.
 */
public class DisabledReceiptExtractor implements ReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(DisabledReceiptExtractor.class);

    public DisabledReceiptExtractor(String reason) {
        log.info("Receipt extraction is disabled ({}); uploads fall back to manual entry", reason);
    }

    @Override
    public ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories) {
        return ExtractionResult.unreadable();
    }

    @Override
    public boolean isDisabled() {
        return true;
    }
}
