package com.misfinanzas.expensetracker.extraction;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ManualOnlyReceiptExtractionServiceTest {

    private final ManualOnlyReceiptExtractionService service = new ManualOnlyReceiptExtractionService("demo profile");

    @Test
    void neverReadsAReceipt() {
        assertThat(service.extract(1L, new byte[] {1}, "image/jpeg").readable()).isFalse();
    }

    @Test
    void reportsScanningAsDisabled() {
        assertThat(service.isDisabled()).isTrue();
        assertThat(service.hasKey(1L)).isFalse();
    }
}
