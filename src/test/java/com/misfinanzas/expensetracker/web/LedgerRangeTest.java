package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerRangeTest {

    private static final Clock CLOCK = PinnedClockConfig.clockAt(PinnedClockConfig.TODAY);
    private static final YearMonth CURRENT = PinnedClockConfig.CURRENT_MONTH;

    private static LedgerRange resolve(String period, String from, String to) {
        return LedgerRange.resolve(period, from, to, CLOCK);
    }

    @Test
    void resolve_defaultsToCurrentMonth() {
        LedgerRange range = resolve(null, null, null);

        assertThat(range.custom()).isFalse();
        assertThat(range.month()).isEqualTo(CURRENT);
        assertThat(range.noticeKey()).isNull();
    }

    @Test
    void resolve_rollsOverFromDecemberToJanuary() {
        LedgerRange december = LedgerRange.resolve(null, null, null,
                PinnedClockConfig.clockAt(LocalDate.of(2026, 12, 31)));

        assertThat(december.month()).isEqualTo(YearMonth.of(2026, 12));
        assertThat(december.nextMonth()).isEqualTo(YearMonth.of(2027, 1));
        assertThat(resolve("2027-01", null, null).previousMonth()).isEqualTo(YearMonth.of(2026, 12));
    }

    @Test
    void resolve_usesPeriod_likeTheDashboard() {
        LedgerRange range = resolve("2024-02", null, null);

        assertThat(range.from()).isEqualTo(LocalDate.of(2024, 2, 1));
        assertThat(range.to()).isEqualTo(LocalDate.of(2024, 2, 29));
        assertThat(range.toUri()).isEqualTo("/transactions?period=2024-02");
        assertThat(resolve("garbage", null, null).month()).isEqualTo(CURRENT);
    }

    @Test
    void resolve_customRange_swapsReversedBounds() {
        LedgerRange range = resolve("2020-01", "2026-05-31", "2026-05-01");

        assertThat(range.custom()).isTrue();
        assertThat(range.from()).isEqualTo(LocalDate.of(2026, 5, 1));
        assertThat(range.to()).isEqualTo(LocalDate.of(2026, 5, 31));
        assertThat(range.toUri()).isEqualTo("/transactions?from=2026-05-01&to=2026-05-31");
    }

    @Test
    void resolve_allowsExactlyFiveYears_includingFromALeapDay() {
        assertThat(resolve(null, "2021-01-01", "2026-01-01").custom()).isTrue();
        assertThat(resolve(null, "2021-01-01", "2026-01-02").noticeKey()).isEqualTo(LedgerRange.TOO_LONG_NOTICE);

        // 2024-02-29 plus five years is 2029-02-28.
        assertThat(resolve(null, "2024-02-29", "2029-02-28").custom()).isTrue();
        assertThat(resolve(null, "2024-02-29", "2029-03-01").noticeKey()).isEqualTo(LedgerRange.TOO_LONG_NOTICE);
        assertThat(resolve(null, "2029-02-28", "2024-02-29").custom()).isTrue(); // reversed
    }

    @Test
    void resolve_rejectsHalfMalformedOrExtremeRanges_withNotice_neverThrowing() {
        assertThat(resolve(null, "2026-01-01", null).noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(resolve(null, " ", "2026-01-01").noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(resolve(null, "2026-02-30", "2026-03-01").noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(resolve(null, "+999999999-12-31", "+999999999-12-01").noticeKey())
                .isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(resolve(null, "-999999999-01-01", "2026-01-01").noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(resolve(null, "1899-12-31", "1900-01-01").noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);

        LedgerRange malformed = resolve("2025-01", "01/02/2026", "2026-03-01");
        assertThat(malformed.noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(malformed.month()).isEqualTo(CURRENT);
    }
}
