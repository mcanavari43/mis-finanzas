package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.service.AmountRejectedException;
import com.misfinanzas.expensetracker.service.IngestExpense;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Spec R13/R14/R18: what a request body must look like before the ingest service sees it. */
class IngestRequestReaderTest {

    private final IngestRequestReader reader = new IngestRequestReader(new ObjectMapper());

    private IngestExpense read(String body) {
        return reader.read(body, null);
    }

    private void assertMalformed(String body) {
        assertThatThrownBy(() -> reader.read(body, null)).isInstanceOf(MalformedIngestRequestException.class);
    }

    @Test
    void readsEveryField() {
        IngestExpense expense = reader.read("""
                {"amount":"1.234,56","currency":"usd","merchant":"  Mercadona ","date":"2026-10-20",
                 "note":" weekly ","ownerId":99,"userId":1,"account":"x","extra":{"a":[1]}}
                """, " key-1 ");

        assertThat(expense.amount().value()).isEqualByComparingTo("1234.56");
        assertThat(expense.currency()).isEqualTo("usd");
        assertThat(expense.merchant()).isEqualTo("Mercadona");
        assertThat(expense.date()).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(expense.note()).isEqualTo("weekly");
        assertThat(expense.idempotencyKey()).isEqualTo("key-1");
    }

    @Test
    void theOptionalFieldsDefaultToNull() {
        IngestExpense expense = read("{\"amount\":5,\"merchant\":\"Bar\"}");

        assertThat(expense.currency()).isNull();
        assertThat(expense.date()).isNull();
        assertThat(expense.note()).isNull();
        assertThat(expense.idempotencyKey()).isNull();
    }

    @Test
    void aJsonNumberAndAStringWithTheSameDigitsDiffer() {
        assertThat(read("{\"amount\":12.500,\"merchant\":\"Bar\"}").amount().value()).isEqualByComparingTo("12.50");
        assertThat(read("{\"amount\":\"12.500\",\"merchant\":\"Bar\"}").amount().value())
                .isEqualByComparingTo("12500.00");
        assertThat(read("{\"amount\":\"$12.50\",\"merchant\":\"Bar\"}").amount().dollarAmbiguous()).isTrue();
    }

    @Test
    void anAmountThatCannotBeReadIsAnAmountRejectionNotAMalformedRequest() {
        assertThatThrownBy(() -> read("{\"amount\":1e2,\"merchant\":\"Bar\"}"))
                .isInstanceOfSatisfying(AmountRejectedException.class,
                        e -> assertThat(e.getCode()).isEqualTo("invalid_amount"));
        assertThatThrownBy(() -> read("{\"amount\":\"1,234\",\"merchant\":\"Bar\"}"))
                .isInstanceOfSatisfying(AmountRejectedException.class,
                        e -> assertThat(e.getCode()).isEqualTo("ambiguous_amount"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "not json", "[]", "null", "\"text\"", "{\"amount\":5,\"merchant\":\"Bar\"} x",
            "{\"amount\":5,\"merchant\":\"Bar\""})
    void aBodyThatIsNotOneJsonObjectIsMalformed(String body) {
        assertMalformed(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"merchant\":\"Bar\"}", "{\"amount\":null,\"merchant\":\"Bar\"}",
            "{\"amount\":true,\"merchant\":\"Bar\"}", "{\"amount\":{\"v\":1},\"merchant\":\"Bar\"}",
            "{\"amount\":[5],\"merchant\":\"Bar\"}"})
    void aMissingOrWronglyTypedAmountIsMalformed(String body) {
        assertMalformed(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"amount\":5}", "{\"amount\":5,\"merchant\":null}", "{\"amount\":5,\"merchant\":\"\"}",
            "{\"amount\":5,\"merchant\":\"   \"}", "{\"amount\":5,\"merchant\":12}",
            "{\"amount\":5,\"merchant\":{\"a\":1}}", "{\"amount\":5,\"merchant\":[\"a\"]}",
            "{\"amount\":5,\"merchant\":true}"})
    void aMissingBlankOrWronglyTypedMerchantIsMalformed(String body) {
        assertMalformed(body);
    }

    @Test
    void theMerchantIsBoundedAt255CharactersAfterTrimming() {
        String longest = "m".repeat(255);

        assertThat(read("{\"amount\":5,\"merchant\":\" " + longest + " \"}").merchant()).isEqualTo(longest);
        assertMalformed("{\"amount\":5,\"merchant\":\"" + longest + "m\"}");
    }

    @Test
    void theNoteIsBoundedAndABlankOneIsAbsent() {
        String longest = "n".repeat(255);

        assertThat(read("{\"amount\":5,\"merchant\":\"Bar\",\"note\":\"" + longest + "\"}").note()).isEqualTo(longest);
        assertThat(read("{\"amount\":5,\"merchant\":\"Bar\",\"note\":\"  \"}").note()).isNull();
        assertThat(read("{\"amount\":5,\"merchant\":\"Bar\",\"note\":null}").note()).isNull();
        assertMalformed("{\"amount\":5,\"merchant\":\"Bar\",\"note\":\"" + longest + "n\"}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13-01", "2026-02-30", "20/10/2026", "2026-10-20T10:00:00", "today", "", "20261020"})
    void aDateThatIsNotIsoIsMalformed(String date) {
        assertMalformed("{\"amount\":5,\"merchant\":\"Bar\",\"date\":\"" + date + "\"}");
    }

    @Test
    void theDatesAtTheEdgesOfTheLedgerYearsAreAccepted() {
        assertThat(read("{\"amount\":5,\"merchant\":\"Bar\",\"date\":\"1900-01-01\"}").date())
                .isEqualTo(LocalDate.of(1900, 1, 1));
        assertThat(read("{\"amount\":5,\"merchant\":\"Bar\",\"date\":\"2200-12-31\"}").date())
                .isEqualTo(LocalDate.of(2200, 12, 31));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1899-12-31", "2201-01-01", "2999-01-01", "+999999999-12-31", "-999999999-01-01",
            "0000-01-01", "-0001-06-15"})
    void aDateOutsideTheLedgerYearsIsMalformed(String date) {
        assertMalformed("{\"amount\":5,\"merchant\":\"Bar\",\"date\":\"" + date + "\"}");
    }

    @Test
    void aMalformedRequestCarriesAStableCodeAndNeverQuotesTheBody() {
        String secret = "s3cr3t-merchant-text";

        assertThat(MalformedIngestRequestException.MALFORMED_REQUEST).isEqualTo("malformed_request");
        assertThatThrownBy(() -> read("{\"amount\":5,\"merchant\":\"" + secret + "\", \"date\": nope-" + secret + "}"))
                .isInstanceOfSatisfying(MalformedIngestRequestException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("malformed_request");
                    assertThat(e.getMessage()).doesNotContain(secret);
                    assertThat(e.getCause()).isNull();
                });
        assertThatThrownBy(() -> read("{\"amount\":5,\"merchant\":\"Bar\",\"date\":\"" + secret + "\"}"))
                .isInstanceOfSatisfying(MalformedIngestRequestException.class, e -> {
                    assertThat(e.getMessage()).doesNotContain(secret);
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void aNumberLiteralOfOverAThousandDigitsIsMalformedNotAServerError() {
        String digits = "9".repeat(1001);

        assertMalformed("{\"amount\":" + digits + ",\"merchant\":\"Bar\"}");
        assertMalformed("{\"amount\":0." + digits + ",\"merchant\":\"Bar\"}");
    }

    @Test
    void theIdempotencyKeyIsBoundedAndNeverBlank() {
        String body = "{\"amount\":5,\"merchant\":\"Bar\"}";

        assertThat(reader.read(body, "k".repeat(100)).idempotencyKey()).hasSize(100);
        assertThatThrownBy(() -> reader.read(body, "k".repeat(101))).isInstanceOf(MalformedIngestRequestException.class);
        assertThatThrownBy(() -> reader.read(body, "   ")).isInstanceOf(MalformedIngestRequestException.class);
        assertThatThrownBy(() -> reader.read(body, "")).isInstanceOf(MalformedIngestRequestException.class);
        assertThat(reader.read(body, null).idempotencyKey()).isNull();
    }

    @Test
    void theAmountIsAlwaysReadAsExactDecimal() {
        assertThat(read("{\"amount\":0.1,\"merchant\":\"Bar\"}").amount().value())
                .isEqualTo(new BigDecimal("0.10"));
    }
}
