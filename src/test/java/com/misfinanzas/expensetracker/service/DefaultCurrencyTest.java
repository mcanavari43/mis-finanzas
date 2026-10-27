package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultCurrencyTest {

    private static final ZoneId BUENOS_AIRES = ZoneId.of("America/Argentina/Buenos_Aires");
    private static final ZoneId ROME = ZoneId.of("Europe/Rome");

    @Test
    void aStoredPreferenceWinsOverTheZone() {
        assertThat(DefaultCurrency.resolve("USD", BUENOS_AIRES)).isEqualTo("USD");
        assertThat(DefaultCurrency.resolve("ARS", ROME)).isEqualTo("ARS");
        assertThat(DefaultCurrency.resolve("BRL", null)).isEqualTo("BRL");
    }

    @ParameterizedTest
    @ValueSource(strings = {"America/Argentina/Buenos_Aires", "America/Argentina/Cordoba",
            "America/Argentina/Ushuaia", "America/Argentina/San_Luis"})
    void automaticIsPesosInEveryArgentineZone(String zone) {
        assertThat(DefaultCurrency.resolve(null, ZoneId.of(zone))).isEqualTo("ARS");
    }

    @ParameterizedTest
    // America/ComodRivadavia is listed too, but the JDK's tzdb has no such id, so ZoneId.of cannot build it here.
    @ValueSource(strings = {"America/Buenos_Aires", "America/Catamarca", "America/Cordoba", "America/Jujuy",
            "America/Mendoza", "America/Rosario"})
    void automaticIsPesosForTheLegacyArgentineAliasesToo(String zone) {
        assertThat(DefaultCurrency.resolve(null, ZoneId.of(zone))).isEqualTo("ARS");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Europe/Rome", "Europe/Madrid", "America/Montevideo", "America/Santiago",
            "America/Sao_Paulo", "UTC"})
    void automaticIsEuroOutsideArgentina(String zone) {
        assertThat(DefaultCurrency.resolve(null, ZoneId.of(zone))).isEqualTo("EUR");
    }

    @Test
    void automaticIsEuroForAnOffsetOrAnUnknownZone() {
        // An offset is not a place: -03:00 is also Brazil, Uruguay, Chile...
        assertThat(DefaultCurrency.resolve(null, ZoneOffset.ofHours(-3))).isEqualTo("EUR");
        assertThat(DefaultCurrency.resolve(null, null)).isEqualTo("EUR");
    }

    @Test
    void aBlankPreferenceMeansAutomatic() {
        assertThat(DefaultCurrency.resolve("", BUENOS_AIRES)).isEqualTo("ARS");
        assertThat(DefaultCurrency.resolve("  ", ROME)).isEqualTo("EUR");
    }

    @Test
    void onlyTheOfferedCodesAreChoices() {
        assertThat(DefaultCurrency.CHOICES).containsExactly("ARS", "EUR", "USD", "BRL", "CLP", "UYU", "MXN", "GBP",
                "CHF");
        assertThat(DefaultCurrency.CHOICES).allSatisfy(code -> assertThat(DefaultCurrency.isChoice(code)).isTrue());
        assertThat(DefaultCurrency.isChoice("ars")).isFalse();
        assertThat(DefaultCurrency.isChoice("JPY")).isFalse();
        assertThat(DefaultCurrency.isChoice("")).isFalse();
        assertThat(DefaultCurrency.isChoice(null)).isFalse();
    }
}
