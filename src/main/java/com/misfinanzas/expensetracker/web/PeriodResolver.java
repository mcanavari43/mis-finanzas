package com.misfinanzas.expensetracker.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;

/**
 * Resolves the dashboard's optional {@code period} request parameter to a
 * concrete date range, defaulting to the current calendar month when absent
 * or malformed (spec: "Period Income vs. Expense Totals" — "defaulting to
 * the current calendar month").
 */
final class PeriodResolver {

    private static final Logger log = LoggerFactory.getLogger(PeriodResolver.class);

    private PeriodResolver() {
    }

    static Period resolve(String period) {
        YearMonth yearMonth = parseOrCurrentMonth(period);
        return new Period(yearMonth.atDay(1), yearMonth.atEndOfMonth());
    }

    private static YearMonth parseOrCurrentMonth(String period) {
        if (period == null || period.isBlank()) {
            return YearMonth.now();
        }
        try {
            return YearMonth.parse(period);
        } catch (DateTimeParseException e) {
            log.warn("Malformed period query param '{}', falling back to current month", period);
            return YearMonth.now();
        }
    }

    record Period(LocalDate from, LocalDate to) {
    }
}
