package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** The model reply is normalized at the extraction boundary: a missing value never becomes the text "null". */
class ExtractionPayloadTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ExtractionResult parse(String json) {
        return AbstractReceiptExtractor.readPayload(objectMapper, json, "test").toReadableResult();
    }

    @Test
    void jsonNullMerchant_isEmpty() {
        ExtractionResult result = parse("{\"merchant\":null,\"total\":\"42.50\",\"date\":\"2026-06-10\","
                + "\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.9}");

        assertThat(result.merchant()).isNull();
        assertThat(result.total()).isEqualByComparingTo("42.50");
        assertThat(result.category()).isEqualTo("Supermercado");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "NULL", " Null ", "none", "N/A", "undefined", "", "   "})
    void placeholderMerchant_isEmpty(String placeholder) {
        ExtractionResult result = parse("{\"merchant\":\"" + placeholder + "\",\"total\":\"42.50\","
                + "\"date\":\"2026-06-10\",\"confidence\":0.9}");

        assertThat(result.merchant()).isNull();
    }

    @Test
    void realMerchant_isTrimmedAndKept() {
        assertThat(parse("{\"merchant\":\"  Mercadona \",\"confidence\":0.9}").merchant()).isEqualTo("Mercadona");
    }

    @Test
    void placeholderInEveryOtherField_isEmptyInsteadOfFailingTheScan() {
        ExtractionResult result = parse("{\"merchant\":\"Mercadona\",\"total\":\"null\",\"date\":\"null\","
                + "\"category\":\"null\",\"currency\":\"null\",\"confidence\":0.9}");

        assertThat(result.readable()).isTrue();
        assertThat(result.merchant()).isEqualTo("Mercadona");
        assertThat(result.total()).isNull();
        assertThat(result.date()).isNull();
        assertThat(result.category()).isNull();
        assertThat(result.currency()).isEqualTo("EUR");
    }

    @Test
    void jsonNullInEveryField_isEmpty() {
        ExtractionResult result = parse("{\"merchant\":null,\"total\":null,\"date\":null,"
                + "\"category\":null,\"currency\":null,\"confidence\":0.9}");

        assertThat(result.total()).isNull();
        assertThat(result.date()).isNull();
        assertThat(result.category()).isNull();
        assertThat(result.currency()).isEqualTo("EUR");
    }

    @Test
    void realValues_areParsed() {
        ExtractionResult result = parse("{\"merchant\":\"Mercadona\",\"total\":\" 42.50 \",\"date\":\"2026-06-10\","
                + "\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.9}");

        assertThat(result.total()).isEqualTo(new BigDecimal("42.50"));
        assertThat(result.date()).isEqualTo(LocalDate.of(2026, 6, 10));
    }
}
