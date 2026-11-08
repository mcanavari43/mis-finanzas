package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminOverviewService.Conversion;
import com.misfinanzas.expensetracker.admin.AdminOverviewService.Funnel;
import com.misfinanzas.expensetracker.admin.AdminOverviewService.Kpi;
import com.misfinanzas.expensetracker.admin.AdminOverviewService.Week;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The arithmetic of the admin home: range parsing, deltas, the week buckets (in the viewer's zone) and bar sizes. */
class AdminOverviewServiceTest {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");
    // Monday 2026-11-02 is the current week; the window starts on Monday 2026-08-17 (11 weeks earlier).
    private static final LocalDate THIS_MONDAY = LocalDate.of(2026, 11, 2);

    @ParameterizedTest
    @ValueSource(strings = {"7", "30", "90", " 90 "})
    void theOfferedRangesAreAccepted(String raw) {
        assertThat(AdminOverviewService.parseRange(raw)).isEqualTo(Integer.parseInt(raw.strip()));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "0", "1", "45", "365", "-7", "abc", "7.0", "7;30", "99999999999999999999"})
    void anythingElseFallsBackToThirtyDays(String raw) {
        assertThat(AdminOverviewService.parseRange(raw)).isEqualTo(30);
    }

    @Test
    void aDeltaIsTheDifferenceToThePreviousRangeWithItsTrend() {
        assertThat(new Kpi(11, 9).delta()).isEqualTo(2);
        assertThat(new Kpi(11, 9).trend()).isEqualTo("up");
        assertThat(new Kpi(2, 5).delta()).isEqualTo(-3);
        assertThat(new Kpi(2, 5).absDelta()).isEqualTo(3);
        assertThat(new Kpi(2, 5).trend()).isEqualTo("down");
        assertThat(new Kpi(4, 4).trend()).isEqualTo("flat");
        assertThat(new Kpi(0, 0).trend()).isEqualTo("flat");
    }

    @Test
    void conversionIsAWholePercentOrNothingWhenNoInvitationWasCreated() {
        // Only settled invitations count: the second argument is how many are used, revoked or expired.
        assertThat(new Conversion(4, 6).percent()).isEqualTo(67);
        assertThat(new Conversion(1, 3).percent()).isEqualTo(33);
        assertThat(new Conversion(0, 5).percent()).isZero();
        assertThat(new Conversion(0, 0).none()).isTrue();
        assertThat(new Conversion(0, 0).percent()).isNull();
        assertThat(new Conversion(1, 1).none()).isFalse();
    }

    private static AdminOverviewService.Attention row(AdminOverviewService.AttentionKind kind, long id) {
        return new AdminOverviewService.Attention(kind, id, "n" + id, "N", Instant.parse("2026-11-08T10:00:00Z"), null);
    }

    private static List<AdminOverviewService.Attention> rows(AdminOverviewService.AttentionKind kind, int count) {
        return java.util.stream.IntStream.rangeClosed(1, count).mapToObj(i -> row(kind, i)).toList();
    }

    @Test
    void manyOpenRequestsDoNotHideAnExpiringInvitationOrAPendingReset() {
        var requests = AdminOverviewService.AttentionKind.REQUEST;
        var invitations = AdminOverviewService.AttentionKind.INVITATION_EXPIRING;
        var resets = AdminOverviewService.AttentionKind.RESET;

        List<AdminOverviewService.Attention> picked = AdminOverviewService.select(rows(requests, 6),
                rows(invitations, 1), rows(resets, 1));

        assertThat(picked).extracting(AdminOverviewService.Attention::kind)
                .containsExactly(requests, requests, requests, requests, invitations, resets);
    }

    @Test
    void attentionTakesThreeRequestsTwoInvitationsThenResetsAndFillsFreeSlotsWithWhatIsLeft() {
        var requests = AdminOverviewService.AttentionKind.REQUEST;
        var invitations = AdminOverviewService.AttentionKind.INVITATION_EXPIRING;
        var resets = AdminOverviewService.AttentionKind.RESET;

        assertThat(AdminOverviewService.select(rows(requests, 5), rows(invitations, 5), rows(resets, 5)))
                .extracting(AdminOverviewService.Attention::kind)
                .containsExactly(requests, requests, requests, invitations, invitations, resets);
        assertThat(AdminOverviewService.select(rows(requests, 9), List.of(), List.of())).hasSize(6);
        assertThat(AdminOverviewService.select(List.of(), rows(invitations, 8), List.of())).hasSize(6);
        assertThat(AdminOverviewService.select(rows(requests, 1), List.of(), rows(resets, 9)))
                .extracting(AdminOverviewService.Attention::kind)
                .containsExactly(requests, resets, resets, resets, resets, resets);
        assertThat(AdminOverviewService.select(List.of(), List.of(), List.of())).isEmpty();
    }

    @Test
    void funnelBarsAreRelativeToTheBiggestStepAndNeverInvisibleWhenNotZero() {
        Funnel funnel = new Funnel(8, 6, 4, 3);
        assertThat(funnel.width(8)).isEqualTo(100);
        assertThat(funnel.width(6)).isEqualTo(75);
        assertThat(funnel.width(4)).isEqualTo(50);
        assertThat(funnel.width(0)).isZero();
        // Accounts can outnumber requests (people invited without asking): the biggest step is the reference.
        assertThat(new Funnel(1, 2, 9, 1).width(9)).isEqualTo(100);
        assertThat(new Funnel(1, 2, 9, 1).width(1)).isEqualTo(11);
        assertThat(new Funnel(1, 0, 1000, 0).width(1)).isEqualTo(1);
        // All zero: no division by zero.
        assertThat(new Funnel(0, 0, 0, 0).width(0)).isZero();
    }

    @Test
    void theWindowIsTwelveMondayFirstWeeksEndingWithTheCurrentOne() {
        List<Week> weeks = AdminOverviewService.bucketWeeks(List.of(), THIS_MONDAY, ROME);

        assertThat(weeks).hasSize(12);
        assertThat(weeks.get(0).start()).isEqualTo(LocalDate.of(2026, 8, 17));
        assertThat(weeks.get(11).start()).isEqualTo(THIS_MONDAY);
        assertThat(weeks).extracting(Week::current).containsExactly(false, false, false, false, false, false, false,
                false, false, false, false, true);
        assertThat(weeks).extracting(Week::count).containsOnly(0);
    }

    @Test
    void instantsAreBucketedByTheViewersCalendarDayNotByUtc() {
        // Sunday 2026-11-01 23:30 UTC is already Monday 00:30 in Rome (UTC+1 after the October clock change),
        // so it belongs to the current week there but to the previous one in UTC.
        Instant sundayLateUtc = Instant.parse("2026-11-01T23:30:00Z");

        List<Week> rome = AdminOverviewService.bucketWeeks(List.of(sundayLateUtc), THIS_MONDAY, ROME);
        List<Week> utc = AdminOverviewService.bucketWeeks(List.of(sundayLateUtc), THIS_MONDAY, ZoneId.of("UTC"));

        assertThat(rome.get(11).count()).isEqualTo(1);
        assertThat(rome.get(10).count()).isZero();
        assertThat(utc.get(11).count()).isZero();
        assertThat(utc.get(10).count()).isEqualTo(1);
    }

    @Test
    void weekEdgesAreInclusiveOnMondayMidnightAndTheWindowIgnoresEverythingOutsideIt() {
        List<Instant> created = List.of(
                // Monday 00:00 Rome of the first week is the first instant in the window.
                LocalDate.of(2026, 8, 17).atStartOfDay(ROME).toInstant(),
                // One second earlier is the previous week: outside.
                LocalDate.of(2026, 8, 17).atStartOfDay(ROME).toInstant().minusSeconds(1),
                // Sunday night of the first week still counts for it.
                LocalDate.of(2026, 8, 23).atTime(23, 59).atZone(ROME).toInstant(),
                // The current week, twice, and a moment in the future beyond it.
                Instant.parse("2026-11-02T10:00:00Z"), Instant.parse("2026-11-05T10:00:00Z"),
                Instant.parse("2026-11-09T00:30:00Z"));

        List<Week> weeks = AdminOverviewService.bucketWeeks(created, THIS_MONDAY, ROME);

        assertThat(weeks.get(0).count()).isEqualTo(2);
        assertThat(weeks.get(11).count()).isEqualTo(2);
        assertThat(weeks.stream().mapToInt(Week::count).sum()).isEqualTo(4);
    }

    @Test
    void barHeightsScaleToTheTallestBarAndAnyNonEmptyWeekIsVisible() {
        assertThat(new Week(THIS_MONDAY, 8, true).barHeight(8, 50)).isEqualTo(50);
        assertThat(new Week(THIS_MONDAY, 4, false).barHeight(8, 50)).isEqualTo(25);
        assertThat(new Week(THIS_MONDAY, 1, false).barHeight(1000, 50)).isEqualTo(2);
        assertThat(new Week(THIS_MONDAY, 0, false).barHeight(8, 50)).isZero();
        assertThat(new Week(THIS_MONDAY, 0, false).barHeight(0, 50)).isZero();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Lucía Romero | LR", "diego.g@gmail.com | DG", "Ana | A", "  ana   maria  perez | AM",
            "'' | ?", "'   ' | ?", "ßeta Gamma | ßG", "_-@ | ?"})
    void initialsComeFromTheFirstTwoWords(String text, String expected) {
        assertThat(AdminOverviewService.initials(text)).isEqualTo(expected);
    }

    @Test
    void anAbsentNoteHasQuestionMarkInitials() {
        assertThat(AdminOverviewService.initials(null)).isEqualTo("?");
    }
}
