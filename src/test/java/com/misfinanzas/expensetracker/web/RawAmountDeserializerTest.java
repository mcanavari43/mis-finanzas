package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pins that the amount reaches the parser as the literal text of the request: a JSON number is never turned into
 * a double or a normalized decimal first (spec R14, S2).
 */
class RawAmountDeserializerTest {

    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private RawAmount amountOf(String json) throws JsonProcessingException {
        return mapper.readValue("{\"amount\":" + json + "}", IngestExpenseRequest.class).amount();
    }

    @Test
    void aJsonNumberKeepsItsLiteralText() throws Exception {
        assertThat(amountOf("12.500")).isEqualTo(new RawAmount("12.500", true));
        assertThat(amountOf("1e2")).isEqualTo(new RawAmount("1e2", true));
        assertThat(amountOf("1500")).isEqualTo(new RawAmount("1500", true));
        assertThat(amountOf("0.10")).isEqualTo(new RawAmount("0.10", true));
    }

    @Test
    void aStringKeepsItsTextAndIsMarkedAsText() throws Exception {
        assertThat(amountOf("\"12.500\"")).isEqualTo(new RawAmount("12.500", false));
        assertThat(amountOf("\"$ 1.500,00\"")).isEqualTo(new RawAmount("$ 1.500,00", false));
    }

    @Test
    void theSameDigitsMeanDifferentThingsAsANumberAndAsAString() throws Exception {
        assertThat(amountOf("12.500").parse().value()).isEqualByComparingTo("12.50");
        assertThat(amountOf("\"12.500\"").parse().value()).isEqualByComparingTo("12500.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "[12.5]", "true", "{\"v\":1}"})
    void anyOtherJsonTypeIsRejected(String json) {
        assertThatThrownBy(() -> amountOf(json)).isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void anAbsentOrNullAmountIsNull() throws Exception {
        assertThat(amountOf("null")).isNull();
        assertThat(mapper.readValue("{}", IngestExpenseRequest.class).amount()).isNull();
    }
}
