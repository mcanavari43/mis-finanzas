package com.misfinanzas.expensetracker.web;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * Resolves the dashboard's optional {@code period} request parameter to a
 * concrete date range, defaulting to the current calendar month when absent
 * (spec: "Period Income vs. Expense Totals" — "defaulting to the current
 * calendar month").
 */
final class PeriodResolver {

    private PeriodResolver() {
    }

    static Period resolve(String period) {
        YearMonth yearMonth = (period == null || period.isBlank())
                ? YearMonth.now()
                : YearMonth.parse(period);
        return new Period(yearMonth.atDay(1), yearMonth.atEndOfMonth());
    }

    record Period(LocalDate from, LocalDate to) {
    }
}
