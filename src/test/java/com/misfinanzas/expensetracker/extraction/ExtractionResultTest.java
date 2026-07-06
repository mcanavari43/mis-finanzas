package com.misfinanzas.expensetracker.extraction;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionResultTest {

    @Test
    void unreadable_returnsAllEmptyFieldsWithReadableFalse() {
        ExtractionResult result = ExtractionResult.unreadable();

        assertThat(result.merchant()).isNull();
        assertThat(result.total()).isNull();
        assertThat(result.date()).isNull();
        assertThat(result.category()).isNull();
        assertThat(result.currency()).isNull();
        assertThat(result.confidence()).isZero();
        assertThat(result.readable()).isFalse();
    }
}
