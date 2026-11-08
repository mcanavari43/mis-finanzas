package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Spec R13/R14: explicit currency, then the text, then the default; and what a bare dollar sign may mean. */
class IngestCurrencyTest {

    private static final ZoneId BUENOS_AIRES = ZoneId.of("America/Argentina/Buenos_Aires");
    private static final ZoneId ROME = ZoneId.of("Europe/Rome");

    private static ParsedAmount text(String raw) {
        return AmountParser.parseText(raw);
    }

    private static ParsedAmount plain() {
        return new ParsedAmount(new BigDecimal("10.00"), null, false);
    }

    private static void assertRejected(ParsedAmount parsed, String explicit, String preference, ZoneId zone,
                                       String code) {
        assertThatThrownBy(() -> IngestCurrency.resolve(parsed, explicit, preference, zone))
                .isInstanceOfSatisfying(AmountRejectedException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void anExplicitCurrencyWinsAndIsNormalizedToUpperCase() {
        assertThat(IngestCurrency.resolve(plain(), "usd", "EUR", ROME)).isEqualTo("USD");
        assertThat(IngestCurrency.resolve(plain(), " gbp ", null, BUENOS_AIRES)).isEqualTo("GBP");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void aMissingOrBlankExplicitCurrencyFallsThroughToTheNextStep(String explicit) {
        assertThat(IngestCurrency.resolve(text("US$5"), explicit, "CLP", ROME)).isEqualTo("USD");
        assertThat(IngestCurrency.resolve(plain(), explicit, "CLP", ROME)).isEqualTo("CLP");
    }

    @Test
    void anExplicitCurrencyResolvesABareDollarSign() {
        assertThat(IngestCurrency.resolve(text("$12.50"), "USD", "EUR", ROME)).isEqualTo("USD");
        assertThat(IngestCurrency.resolve(text("$12.50"), "eur", null, ROME)).isEqualTo("EUR");
    }

    @Test
    void aSymbolOrCodeInTheTextThatContradictsTheExplicitCurrencyIsRejected() {
        assertRejected(text("€10"), "USD", null, ROME, AmountRejectedException.INVALID_CURRENCY);
        assertRejected(text("US$5"), "EUR", null, ROME, AmountRejectedException.INVALID_CURRENCY);
        assertThat(IngestCurrency.resolve(text("€10"), "EUR", null, ROME)).isEqualTo("EUR");
    }

    @ParameterizedTest
    @ValueSource(strings = {"XXX", "XTS", "xxx", "xts", "XAU", "XDR", "XBA"})
    void aPseudoCurrencyIsRejectedWhateverTheCase(String explicit) {
        assertRejected(plain(), explicit, null, ROME, AmountRejectedException.INVALID_CURRENCY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"US", "USDD", "U$D", "12A", "ZZZ", "EU R"})
    void anExplicitCodeThatIsNotAnIsoCurrencyIsRejected(String explicit) {
        assertRejected(plain(), explicit, null, ROME, AmountRejectedException.INVALID_CURRENCY);
    }

    @Test
    void everyCurrencyTheSettingsPageOffersIsAcceptedIncludingTheOneWithoutDecimals() {
        assertThat(Currency.getInstance("CLP").getDefaultFractionDigits()).isZero();
        for (String code : DefaultCurrency.CHOICES) {
            assertThat(IngestCurrency.resolve(plain(), code, null, ROME)).as(code).isEqualTo(code);
        }
        assertThat(DefaultCurrency.CHOICES).isNotEmpty();
    }

    @Test
    void aTextSymbolOrCodeNamesTheCurrencyWhateverThePreference() {
        for (String preference : List.of("ARS", "EUR", "CLP")) {
            assertThat(IngestCurrency.resolve(text("US$5"), null, preference, ROME)).as(preference).isEqualTo("USD");
        }
        assertThat(IngestCurrency.resolve(text("12.50 GBP"), null, "ARS", BUENOS_AIRES)).isEqualTo("GBP");
        assertThat(IngestCurrency.resolve(text("€10"), null, "USD", ROME)).isEqualTo("EUR");
    }

    @Test
    void withoutAnyCurrencyTheDefaultAppliesPreferenceFirstThenTheTokenZone() {
        assertThat(IngestCurrency.resolve(plain(), null, "CLP", ROME)).isEqualTo("CLP");
        assertThat(IngestCurrency.resolve(plain(), null, null, BUENOS_AIRES)).isEqualTo("ARS");
        assertThat(IngestCurrency.resolve(plain(), null, null, ROME)).isEqualTo("EUR");
    }

    @Test
    void aBareDollarSignMeansTheDefaultWhenTheDefaultIsADollarSignCurrency() {
        assertThat(IngestCurrency.resolve(text("$12.50"), null, "USD", ROME)).isEqualTo("USD");
        assertThat(IngestCurrency.resolve(text("$ 1.500,00"), null, null, BUENOS_AIRES)).isEqualTo("ARS");
        assertThat(IngestCurrency.resolve(text("$1500"), null, "ARS", ROME)).isEqualTo("ARS");
        assertThat(IngestCurrency.resolve(text("$5"), null, "CLP", ROME)).isEqualTo("CLP");
        assertThat(IngestCurrency.resolve(text("$5"), null, "UYU", ROME)).isEqualTo("UYU");
        assertThat(IngestCurrency.resolve(text("$5"), null, "MXN", ROME)).isEqualTo("MXN");
    }

    @Test
    void aBareDollarSignIsAmbiguousWhenTheDefaultIsAnyOtherCurrency() {
        assertRejected(text("$12.50"), null, null, ROME, AmountRejectedException.AMBIGUOUS_AMOUNT);
        for (String preference : List.of("EUR", "BRL", "GBP", "CHF")) {
            assertRejected(text("$12.50"), null, preference, BUENOS_AIRES, AmountRejectedException.AMBIGUOUS_AMOUNT);
        }
    }

    @Test
    void theDollarSignSetIsExactlyTheOneSpecR14Names() {
        assertThat(IngestCurrency.DOLLAR_SIGN).containsExactlyInAnyOrder("ARS", "USD", "CLP", "UYU", "MXN");
    }
}
