package com.misfinanzas.expensetracker.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * Resolves the dashboard's optional {@code period} request parameter to a
 * concrete date range, defaulting to the current calendar month (from the
 * injected {@link Clock}) when absent, malformed, or outside
 * {@value #MIN_YEAR}-{@value #MAX_YEAR} (spec: "Period Income vs. Expense
 * Totals" - "defaulting to the current calendar month").
 */
final class PeriodResolver {

    private static final Logger log = LoggerFactory.getLogger(PeriodResolver.class);

    /** Years accepted from request parameters; keeps date arithmetic far from overflow. */
    static final int MIN_YEAR = 1900;
    static final int MAX_YEAR = 2200;

    private PeriodResolver() {
    }

    static Period resolve(String period, Clock clock) {
        YearMonth yearMonth = parseOrCurrentMonth(period, clock);
        return new Period(yearMonth.atDay(1), yearMonth.atEndOfMonth());
    }

    static boolean isSupportedYear(int year) {
        return year >= MIN_YEAR && year <= MAX_YEAR;
    }

    private static YearMonth parseOrCurrentMonth(String period, Clock clock) {
        if (period == null || period.isBlank()) {
            return YearMonth.now(clock);
        }
        try {
            YearMonth parsed = YearMonth.parse(period.trim());
            if (isSupportedYear(parsed.getYear())) {
                return parsed;
            }
        } catch (DateTimeException e) {
            // fall through to the current month
        }
        log.warn("Malformed or out-of-range period query param ({} chars), falling back to current month",
                period.length());
        return YearMonth.now(clock);
    }

    record Period(LocalDate from, LocalDate to) {
    }
}
