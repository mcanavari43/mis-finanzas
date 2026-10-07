package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerRangeTest {

    @Test
    void resolve_defaultsToCurrentMonth() {
        LedgerRange range = LedgerRange.resolve(null, null, null);

        assertThat(range.custom()).isFalse();
        assertThat(range.month()).isEqualTo(YearMonth.now());
        assertThat(range.noticeKey()).isNull();
    }

    @Test
    void resolve_usesPeriod_likeTheDashboard() {
        LedgerRange range = LedgerRange.resolve("2024-02", null, null);

        assertThat(range.from()).isEqualTo(LocalDate.of(2024, 2, 1));
        assertThat(range.to()).isEqualTo(LocalDate.of(2024, 2, 29));
        assertThat(range.toUri()).isEqualTo("/transactions?period=2024-02");
        assertThat(LedgerRange.resolve("garbage", null, null).month()).isEqualTo(YearMonth.now());
    }

    @Test
    void resolve_customRange_swapsReversedBounds_andAllowsExactlyFiveYears() {
        LedgerRange range = LedgerRange.resolve("2020-01", "2026-05-31", "2026-05-01");
        assertThat(range.custom()).isTrue();
        assertThat(range.from()).isEqualTo(LocalDate.of(2026, 5, 1));
        assertThat(range.to()).isEqualTo(LocalDate.of(2026, 5, 31));
        assertThat(range.toUri()).isEqualTo("/transactions?from=2026-05-01&to=2026-05-31");

        assertThat(LedgerRange.resolve(null, "2021-01-01", "2026-01-01").custom()).isTrue();
        assertThat(LedgerRange.resolve(null, "2021-01-01", "2026-01-02").noticeKey())
                .isEqualTo(LedgerRange.TOO_LONG_NOTICE);
    }

    @Test
    void resolve_rejectsHalfOrMalformedRanges_withNotice() {
        assertThat(LedgerRange.resolve(null, "2026-01-01", null).noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(LedgerRange.resolve(null, " ", "2026-01-01").noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        LedgerRange malformed = LedgerRange.resolve("2025-01", "01/02/2026", "2026-03-01");
        assertThat(malformed.noticeKey()).isEqualTo(LedgerRange.INVALID_NOTICE);
        assertThat(malformed.month()).isEqualTo(YearMonth.now());
    }
}
