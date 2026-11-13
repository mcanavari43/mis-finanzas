package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The human date rules against a fixed clock, in Spanish and Italian. "Now" is 2026-10-16 10:00 UTC, which is 12:00
 * in Rome (CEST, UTC+2).
 */
class ViewerDatesTest {

    private static final Instant NOW = Instant.parse("2026-10-16T10:00:00Z");
    private static final Locale ES = Locale.forLanguageTag("es");
    private static final Locale IT = Locale.forLanguageTag("it");
    private static final ZoneId ROME = ZoneId.of("Europe/Rome");

    private ResourceBundleMessageSource messages;

    @BeforeEach
    void bundles() {
        messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
    }

    private ViewerDates dates(ZoneId zone, Locale locale) {
        return new ViewerDates(Clock.fixed(NOW, ZoneOffset.UTC), zone, locale, messages);
    }

    private String es(String isoInstant) {
        return dates(ROME, ES).format(Instant.parse(isoInstant));
    }

    private String it(String isoInstant) {
        return dates(ROME, IT).format(Instant.parse(isoInstant));
    }

    @Test
    void underAMinuteIsNow() {
        assertThat(es("2026-10-16T09:59:30Z")).isEqualTo("ahora");
        assertThat(it("2026-10-16T09:59:30Z")).isEqualTo("adesso");
        assertThat(es("2026-10-16T10:00:00Z")).as("exactly now").isEqualTo("ahora");
    }

    @Test
    void underAnHourIsMinutesAgo() {
        assertThat(es("2026-10-16T09:59:00Z")).isEqualTo("hace 1 min");
        assertThat(es("2026-10-16T09:55:00Z")).isEqualTo("hace 5 min");
        assertThat(es("2026-10-16T09:00:01Z")).isEqualTo("hace 59 min");
        assertThat(it("2026-10-16T09:55:00Z")).isEqualTo("5 min fa");
    }

    @Test
    void underADayIsHoursAgoRoundedDown() {
        assertThat(es("2026-10-16T09:00:00Z")).isEqualTo("hace 1 h");
        assertThat(es("2026-10-16T06:30:00Z")).isEqualTo("hace 3 h");
        assertThat(es("2026-10-15T10:00:01Z")).isEqualTo("hace 23 h");
        assertThat(it("2026-10-16T06:30:00Z")).isEqualTo("3 h fa");
    }

    @Test
    void aDayOrMoreAgoOnTheDayBeforeIsYesterdayWithTheClockTimeInTheViewersZone() {
        // 07:30Z is 09:30 in Rome; the day before "today" (16th) in Rome is the 15th.
        assertThat(es("2026-10-15T07:30:00Z")).isEqualTo("ayer 09:30");
        assertThat(it("2026-10-15T07:30:00Z")).isEqualTo("ieri 09:30");
    }

    @Test
    void theClockTimeIsOnlyTheHourAndMinuteInTheViewersZone() {
        Instant instant = Instant.parse("2026-10-14T22:30:00Z");

        assertThat(dates(ROME, ES).clock(instant)).isEqualTo("00:30");
        assertThat(dates(ZoneId.of("America/Argentina/Buenos_Aires"), IT).clock(instant)).isEqualTo("19:30");
        assertThat(dates(ROME, ES).clock(null)).isEmpty();
    }

    @Test
    void otherDaysShowDayMonthAndTime() {
        assertThat(es("2026-10-10T08:30:00Z")).isEqualTo("10 oct 10:30");
        assertThat(it("2026-10-10T08:30:00Z")).isEqualTo("10 ott 10:30");
        assertThat(es("2026-01-05T08:30:00Z")).isEqualTo("5 ene 09:30");
    }

    @Test
    void aDifferentYearIsShown() {
        assertThat(es("2025-10-10T08:30:00Z")).isEqualTo("10 oct 2025 10:30");
        assertThat(it("2025-10-10T08:30:00Z")).isEqualTo("10 ott 2025 10:30");
    }

    @Test
    void theDayBoundaryIsTheViewersNotUtc() {
        // 22:30Z on the 14th is 00:30 on the 15th in Rome: "yesterday" there, but the 14th in UTC.
        Instant instant = Instant.parse("2026-10-14T22:30:00Z");

        assertThat(dates(ROME, ES).format(instant)).isEqualTo("ayer 00:30");
        assertThat(dates(ZoneOffset.UTC, ES).format(instant)).isEqualTo("14 oct 22:30");
    }

    @Test
    void theSameInstantReadsDifferentlyInAnotherZone() {
        Instant instant = Instant.parse("2026-10-10T08:30:00Z");

        assertThat(dates(ZoneId.of("America/Argentina/Buenos_Aires"), ES).format(instant)).isEqualTo("10 oct 05:30");
        assertThat(dates(ZoneId.of("Asia/Tokyo"), ES).format(instant)).isEqualTo("10 oct 17:30");
    }

    @Test
    void theYearBoundaryUsesTheViewersZoneToo() {
        // 23:30Z on 31 Dec 2025 is already 1 Jan 2026 in Rome: the same year as "now", so no year is printed.
        assertThat(es("2025-12-31T23:30:00Z")).isEqualTo("1 ene 00:30");
        assertThat(dates(ZoneOffset.UTC, ES).format(Instant.parse("2025-12-31T23:30:00Z")))
                .isEqualTo("31 dic 2025 23:30");
    }

    @Test
    void theFutureNeverReadsAgo() {
        assertThat(es("2026-10-16T14:00:00Z")).isEqualTo("hoy 16:00");
        assertThat(es("2026-10-16T10:00:30Z")).isEqualTo("hoy 12:00");
        assertThat(es("2026-10-17T07:00:00Z")).isEqualTo("mañana 09:00");
        assertThat(it("2026-10-17T07:00:00Z")).isEqualTo("domani 09:00");
        assertThat(it("2026-10-16T14:00:00Z")).isEqualTo("oggi 16:00");
        assertThat(es("2026-10-20T07:00:00Z")).isEqualTo("20 oct 09:00");
    }

    @Test
    void theIsoFormIsTheInstantAndTheTooltipIsTheFullLocalDate() {
        Instant instant = Instant.parse("2026-10-10T08:30:00Z");

        assertThat(dates(ROME, ES).iso(instant)).isEqualTo("2026-10-10T08:30:00Z");
        assertThat(dates(ROME, ES).absolute(instant)).isEqualTo("10 oct 2026 10:30 CEST");
        assertThat(dates(ZoneId.of("Asia/Tokyo"), IT).absolute(instant)).startsWith("10 ott 2026 17:30");
    }

    @Test
    void nullReadsAsNothing() {
        ViewerDates dates = dates(ROME, ES);

        assertThat(dates.format(null)).isEmpty();
        assertThat(dates.iso(null)).isEmpty();
        assertThat(dates.absolute(null)).isEmpty();
    }
}
