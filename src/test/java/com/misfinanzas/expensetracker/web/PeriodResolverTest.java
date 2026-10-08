package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class PeriodResolverTest {

    private static final Clock CLOCK = PinnedClockConfig.clockAt(PinnedClockConfig.TODAY);
    private static final YearMonth CURRENT = PinnedClockConfig.CURRENT_MONTH;

    @Test
    void resolve_returnsCurrentCalendarMonth_whenPeriodIsNull() {
        PeriodResolver.Period period = PeriodResolver.resolve(null, CLOCK);

        assertThat(period.from()).isEqualTo(CURRENT.atDay(1));
        assertThat(period.to()).isEqualTo(CURRENT.atEndOfMonth());
    }

    @Test
    void resolve_usesTheClockZone_forTheCurrentMonth() {
        // 23:30 UTC on Dec 31 is already January 1st in Madrid.
        Clock newYearInMadrid = PinnedClockConfig.clockAt(java.time.Instant.parse("2026-12-31T23:30:00Z"));

        assertThat(PeriodResolver.resolve(null, newYearInMadrid).from()).isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test
    void resolve_parsesExplicitYearMonthPeriod() {
        PeriodResolver.Period period = PeriodResolver.resolve("2026-06", CLOCK);

        assertThat(period.from()).isEqualTo(LocalDate.of(2026, 6, 1));
        assertThat(period.to()).isEqualTo(LocalDate.of(2026, 6, 30));
    }

    @Test
    void resolve_fallsBackToCurrentCalendarMonth_whenPeriodIsMalformed() {
        assertThat(PeriodResolver.resolve("abc", CLOCK).from()).isEqualTo(CURRENT.atDay(1));
        assertThat(PeriodResolver.resolve("2026-13", CLOCK).from()).isEqualTo(CURRENT.atDay(1));
    }

    @Test
    void resolve_fallsBackToCurrentMonth_forYearsOutsideTheSupportedRange() {
        assertThat(PeriodResolver.resolve("+999999999-12", CLOCK).from()).isEqualTo(CURRENT.atDay(1));
        assertThat(PeriodResolver.resolve("1899-12", CLOCK).from()).isEqualTo(CURRENT.atDay(1));
        assertThat(PeriodResolver.resolve("2201-01", CLOCK).from()).isEqualTo(CURRENT.atDay(1));
        assertThat(PeriodResolver.resolve("2200-12", CLOCK).to()).isEqualTo(LocalDate.of(2200, 12, 31));
    }

    @Test
    void resolve_handlesDecemberToJanuaryRollover() {
        PeriodResolver.Period period = PeriodResolver.resolve("2025-12", CLOCK);

        assertThat(period.from()).isEqualTo(LocalDate.of(2025, 12, 1));
        assertThat(period.to()).isEqualTo(LocalDate.of(2025, 12, 31));
    }

    @Test
    void resolve_handlesLeapYearFebruary_endsOn29th() {
        assertThat(PeriodResolver.resolve("2028-02", CLOCK).to()).isEqualTo(LocalDate.of(2028, 2, 29));
        assertThat(PeriodResolver.resolve("2026-02", CLOCK).to()).isEqualTo(LocalDate.of(2026, 2, 28));
    }
}
