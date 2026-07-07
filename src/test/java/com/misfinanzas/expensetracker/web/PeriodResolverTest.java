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
}
