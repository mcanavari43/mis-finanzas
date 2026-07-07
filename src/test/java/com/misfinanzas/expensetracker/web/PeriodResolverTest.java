package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class PeriodResolverTest {

    @Test
    void resolve_returnsCurrentCalendarMonth_whenPeriodIsNull() {
        PeriodResolver.Period period = PeriodResolver.resolve(null);

        YearMonth currentMonth = YearMonth.now();
        assertThat(period.from()).isEqualTo(currentMonth.atDay(1));
        assertThat(period.to()).isEqualTo(currentMonth.atEndOfMonth());
    }

    @Test
    void resolve_parsesExplicitYearMonthPeriod() {
        PeriodResolver.Period period = PeriodResolver.resolve("2026-06");

        assertThat(period.from()).isEqualTo(LocalDate.of(2026, 6, 1));
        assertThat(period.to()).isEqualTo(LocalDate.of(2026, 6, 30));
    }

    @Test
    void resolve_fallsBackToCurrentCalendarMonth_whenPeriodIsMalformed() {
        PeriodResolver.Period period = PeriodResolver.resolve("abc");

        YearMonth currentMonth = YearMonth.now();
        assertThat(period.from()).isEqualTo(currentMonth.atDay(1));
        assertThat(period.to()).isEqualTo(currentMonth.atEndOfMonth());
    }

    @Test
    void resolve_fallsBackToCurrentCalendarMonth_whenPeriodHasInvalidMonthValue() {
        PeriodResolver.Period period = PeriodResolver.resolve("2026-13");

        YearMonth currentMonth = YearMonth.now();
        assertThat(period.from()).isEqualTo(currentMonth.atDay(1));
        assertThat(period.to()).isEqualTo(currentMonth.atEndOfMonth());
    }

    @Test
    void resolve_handlesDecemberToJanuaryRollover() {
        PeriodResolver.Period period = PeriodResolver.resolve("2025-12");

        assertThat(period.from()).isEqualTo(LocalDate.of(2025, 12, 1));
        assertThat(period.to()).isEqualTo(LocalDate.of(2025, 12, 31));
    }

    @Test
    void resolve_handlesLeapYearFebruary_endsOn29th() {
        PeriodResolver.Period period = PeriodResolver.resolve("2028-02");

        assertThat(period.from()).isEqualTo(LocalDate.of(2028, 2, 1));
        assertThat(period.to()).isEqualTo(LocalDate.of(2028, 2, 29));
    }

    @Test
    void resolve_handlesNonLeapYearFebruary_endsOn28th() {
        PeriodResolver.Period period = PeriodResolver.resolve("2026-02");

        assertThat(period.from()).isEqualTo(LocalDate.of(2026, 2, 1));
        assertThat(period.to()).isEqualTo(LocalDate.of(2026, 2, 28));
    }
}
