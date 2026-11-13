package com.misfinanzas.expensetracker.web;

import org.springframework.web.util.UriComponentsBuilder;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * The date range shown by the ledger, resolved from its query parameters.
 *
 * <p>Rules:
 * <ul>
 *   <li>{@code from} and {@code to} (ISO {@code yyyy-MM-dd}) form a custom
 *       range and win over {@code period}. Reversed bounds are swapped
 *       silently (the intent is unambiguous).</li>
 *   <li>Only one bound, an unparsable bound, a year outside
 *       {@link PeriodResolver#MIN_YEAR}-{@link PeriodResolver#MAX_YEAR}, or a
 *       span longer than {@link #MAX_SPAN_YEARS} years is rejected: the current month is shown
 *       with a localized notice ({@link #noticeKey()}), never an error page.</li>
 *   <li>Otherwise {@code period} ({@code yyyy-MM}) is resolved exactly like
 *       the dashboard, via {@link PeriodResolver} (absent or malformed means
 *       the current month).</li>
 * </ul>
 *
 * <p>{@link #toUri()} rebuilds a ledger URL only from the parsed dates, so a
 * range carried through a form can never redirect anywhere but the ledger.
 */
public record LedgerRange(LocalDate from, LocalDate to, boolean custom, String noticeKey) {

    static final int MAX_SPAN_YEARS = 5;
    static final String INVALID_NOTICE = "ledger.range.invalid";
    static final String TOO_LONG_NOTICE = "ledger.range.tooLong";
    private static final String LEDGER_PATH = "/transactions";

    static LedgerRange resolve(String period, String from, String to, Clock clock) {
        boolean hasFrom = from != null && !from.isBlank();
        boolean hasTo = to != null && !to.isBlank();
        if (hasFrom || hasTo) {
            if (!(hasFrom && hasTo)) {
                return currentMonth(INVALID_NOTICE, clock);
            }
            LocalDate start;
            LocalDate end;
            try {
                start = LocalDate.parse(from.trim());
                end = LocalDate.parse(to.trim());
            } catch (DateTimeException e) {
                return currentMonth(INVALID_NOTICE, clock);
            }
            if (!PeriodResolver.isSupportedYear(start.getYear()) || !PeriodResolver.isSupportedYear(end.getYear())) {
                return currentMonth(INVALID_NOTICE, clock);
            }
            if (start.isAfter(end)) {
                LocalDate swap = start;
                start = end;
                end = swap;
            }
            if (end.isAfter(start.plusYears(MAX_SPAN_YEARS))) {
                return currentMonth(TOO_LONG_NOTICE, clock);
            }
            return new LedgerRange(start, end, true, null);
        }
        PeriodResolver.Period resolved = PeriodResolver.resolve(period, clock);
        return new LedgerRange(resolved.from(), resolved.to(), false, null);
    }

    static LedgerRange ofMonth(YearMonth month) {
        return new LedgerRange(month.atDay(1), month.atEndOfMonth(), false, null);
    }

    private static LedgerRange currentMonth(String noticeKey, Clock clock) {
        YearMonth month = YearMonth.now(clock);
        return new LedgerRange(month.atDay(1), month.atEndOfMonth(), false, noticeKey);
    }

    /** The month shown in period mode (the month of {@code from}). */
    public YearMonth month() {
        return YearMonth.from(from);
    }

    public YearMonth previousMonth() {
        return month().minusMonths(1);
    }

    public YearMonth nextMonth() {
        return month().plusMonths(1);
    }

    /** Ledger URL showing this same range, built only from parsed values. */
    public String toUri() {
        return toUri(false);
    }

    /** Same, keeping the ledger's "to review" filter on when {@code review} is set. */
    public String toUri(boolean review) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(LEDGER_PATH);
        if (custom) {
            builder.queryParam("from", from).queryParam("to", to);
        } else {
            builder.queryParam("period", month());
        }
        if (review) {
            builder.queryParam("review", "true");
        }
        return builder.build().toUriString();
    }
}
