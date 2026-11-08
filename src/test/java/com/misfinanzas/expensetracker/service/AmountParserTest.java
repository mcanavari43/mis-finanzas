package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Spec R14: the amount text table, every row of it. */
class AmountParserTest {

    private static BigDecimal text(String raw) {
        return AmountParser.parseText(raw).value();
    }

    private static void assertRejected(String raw, String code) {
        assertThatThrownBy(() -> AmountParser.parseText(raw))
                .as("text <%s>", raw)
                .isInstanceOfSatisfying(AmountRejectedException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"12,50|12.50", "12.50|12.50", "1.234,56|1234.56", "1,234.56|1234.56",
            "1234,56|1234.56", "1,234,567.89|1234567.89", "0,50|0.50", "0.50|0.50", "1234.56|1234.56", "12.5|12.50",
            "12,00|12.00", "7|7.00", "1234|1234.00", "9,999,999,999.99|9999999999.99",
            "9999999999.99|9999999999.99"})
    void acceptsPlainDecimalsAndConsistentGroupings(String raw, String expected) {
        assertThat(text(raw)).isEqualByComparingTo(expected).extracting(BigDecimal::scale).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"12.500, 12500.00", "1.234, 1234.00", "1.005, 1005.00", "1.234.567, 1234567.00",
            "1.234.567.890, 1234567890.00"})
    void aDotFollowedByThreeDigitsIsAThousandsSeparator(String raw, String expected) {
        assertThat(text(raw)).isEqualByComparingTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"12,500", "1,234", "1,234,567"})
    void aCommaFollowedByThreeDigitsStaysAmbiguous(String raw) {
        assertRejected(raw, AmountRejectedException.AMBIGUOUS_AMOUNT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.500", "012.500", "1234.500", ".500", "012,50", ".50", "012", "1.2.3,4,5", "1.23.456",
            "1,234.567", "1.234,567", "12,0000", "12.0000", "1.0050", "0", "0,00", "0.00", "-5", "(5.00)", "",
            "   ", "12.", "abc", "1e2", "NaN", "Infinity", "+5", "10,000,000,000.00", "10000000000.00"})
    void rejectsTheShapesThatCannotBeReadSafely(String raw) {
        assertThatThrownBy(() -> AmountParser.parseText(raw)).isInstanceOf(AmountRejectedException.class);
    }

    @Test
    void rejectsNullAndAStringOverSixtyFourCharacters() {
        assertRejected(null, AmountRejectedException.INVALID_AMOUNT);
        assertRejected("1".repeat(65), AmountRejectedException.INVALID_AMOUNT);
        assertThat(text("1".repeat(10))).isEqualByComparingTo("1111111111.00");
    }

    @Test
    void trimsRegularNarrowAndNonBreakingSpacesAtTheEndsButNeverInsideDigits() {
        assertThat(text("  12,50 ")).isEqualByComparingTo("12.50");
        assertThat(text(" 12,50 ")).isEqualByComparingTo("12.50");
        assertRejected("1 234,56", AmountRejectedException.INVALID_AMOUNT);
        assertRejected("1 234,56", AmountRejectedException.INVALID_AMOUNT);
    }

    @Test
    void aNarrowOrNonBreakingSpaceInsideTheDigitsIsRejected() {
        assertRejected("1 234,56", AmountRejectedException.INVALID_AMOUNT);
        assertRejected("1 234,56", AmountRejectedException.INVALID_AMOUNT);
        assertRejected("1 234,56", AmountRejectedException.INVALID_AMOUNT);
        assertThat(text(" 12,50 ")).isEqualByComparingTo("12.50");
    }

    @Test
    void stripsOneCurrencyTokenAndReportsItAsAHint() {
        assertThat(AmountParser.parseText("€10,50")).isEqualTo(new ParsedAmount(new BigDecimal("10.50"), "EUR", false));
        assertThat(AmountParser.parseText("10,50 €").currencyOrNull()).isEqualTo("EUR");
        assertThat(AmountParser.parseText("£ 3.20").currencyOrNull()).isEqualTo("GBP");
        assertThat(AmountParser.parseText("US$12.50")).isEqualTo(new ParsedAmount(new BigDecimal("12.50"), "USD", false));
        assertThat(AmountParser.parseText("12.50 US$").currencyOrNull()).isEqualTo("USD");
        assertThat(AmountParser.parseText("CHF 10").currencyOrNull()).isEqualTo("CHF");
        assertThat(AmountParser.parseText("12.50 GBP").currencyOrNull()).isEqualTo("GBP");
        assertThat(AmountParser.parseText("EUR 10,50").currencyOrNull()).isEqualTo("EUR");
        assertThat(AmountParser.parseText("12,50").currencyOrNull()).isNull();
    }

    @Test
    void aBareDollarSignIsFlaggedAndCarriesNoCurrency() {
        assertThat(AmountParser.parseText("$12.50")).isEqualTo(new ParsedAmount(new BigDecimal("12.50"), null, true));
        assertThat(AmountParser.parseText("$ 12.500")).isEqualTo(new ParsedAmount(new BigDecimal("12500.00"), null, true));
        assertThat(AmountParser.parseText("1.500,00 $").dollarAmbiguous()).isTrue();
        assertThat(AmountParser.parseText("12.50").dollarAmbiguous()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"¥1000", "1000¥", "R$ 10,00", "10,00 R$", "$12 USD", "usd 5", "5 usd", "5 EUR EUR", "€ $5"})
    void rejectsSymbolsThatAreNotInTheMapAndMoreThanOneToken(String raw) {
        assertRejected(raw, AmountRejectedException.INVALID_AMOUNT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"5 XXX", "XTS 5", "XAU 5", "XDR 5", "XBA 5", "5 ZZZ"})
    void aPseudoCodeOrAnUnknownCodeInTheTextIsAnInvalidCurrency(String raw) {
        assertRejected(raw, AmountRejectedException.INVALID_CURRENCY);
    }

    @Test
    void aJsonNumberLiteralKeepsItsDecimalPointAndRejectsExcessScale() {
        assertThat(AmountParser.parseNumberLiteral("12.5").value()).isEqualByComparingTo("12.50");
        assertThat(AmountParser.parseNumberLiteral("12.500").value()).isEqualByComparingTo("12.50");
        assertThat(AmountParser.parseNumberLiteral("12.0000").value()).isEqualByComparingTo("12.00");
        assertThat(AmountParser.parseNumberLiteral("1500").value()).isEqualByComparingTo("1500.00");
        assertThat(AmountParser.parseNumberLiteral("100").value().scale()).isEqualTo(2);
        assertThat(AmountParser.parseNumberLiteral("9999999999.99").value()).isEqualByComparingTo("9999999999.99");
        assertThat(AmountParser.parseNumberLiteral("12.5")).isEqualTo(new ParsedAmount(new BigDecimal("12.50"), null, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.005", "1.234", "1e2", "1E2", "-5", "0", "0.00", "10000000000", "NaN", "", "1.", ".5"})
    void aJsonNumberLiteralThatIsNotAPositiveTwoDecimalValueIsRejected(String literal) {
        assertThatThrownBy(() -> AmountParser.parseNumberLiteral(literal))
                .isInstanceOf(AmountRejectedException.class);
    }

    @Test
    void theSixtyFourCharacterCapAppliesToJsonLiteralsToo() {
        assertThatThrownBy(() -> AmountParser.parseNumberLiteral("1." + "0".repeat(70)))
                .isInstanceOf(AmountRejectedException.class);
    }
}
