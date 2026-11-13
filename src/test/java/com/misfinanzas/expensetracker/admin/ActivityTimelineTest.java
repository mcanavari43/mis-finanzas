package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.ActivityTimeline.Day;
import com.misfinanzas.expensetracker.admin.ActivityTimeline.Icon;
import com.misfinanzas.expensetracker.admin.AdminAccountService.ActivityView;
import com.misfinanzas.expensetracker.domain.AuditAction;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityTimelineTest {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");
    private static final ZoneId BUENOS_AIRES = ZoneId.of("America/Argentina/Buenos_Aires");
    /** Friday 13 November 2026, 10:00 in Rome. */
    private static final Clock NOW = Clock.fixed(Instant.parse("2026-11-13T09:00:00Z"), ZoneOffset.UTC);

    private static ActivityView entry(String at, AuditAction action) {
        return new ActivityView("boss@example.com", null, action, null, null, false, Instant.parse(at));
    }

    private static ActivityView entry(String at) {
        return entry(at, AuditAction.USER_DISABLED);
    }

    private static List<String> instants(Day day) {
        return day.items().stream().map(item -> item.activity().createdAt().toString()).toList();
    }

    @Test
    void namesTodayAndYesterdayAndPrintsAnyOtherDayAsADate() {
        List<Day> days = ActivityTimeline.group(List.of(entry("2026-11-13T08:00:00Z"),
                entry("2026-11-12T08:00:00Z"), entry("2026-11-02T08:00:00Z"), entry("2025-12-30T08:00:00Z")),
                ROME, NOW);

        assertThat(days).extracting(Day::date).containsExactly(LocalDate.of(2026, 11, 13),
                LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 2), LocalDate.of(2025, 12, 30));
        assertThat(days).extracting(Day::labelKey).containsExactly("admin.activity.day.today",
                "admin.activity.day.yesterday", null, null);
        assertThat(days).extracting(Day::patternKey).containsExactly("admin.activity.day.pattern",
                "admin.activity.day.pattern", "admin.activity.day.pattern", "admin.activity.day.patternWithYear");
        assertThat(days).extracting(Day::isToday).containsExactly(true, false, false, false);
    }

    @Test
    void theShortDayOfTheSpringClockChangeStillEndsAtLocalMidnight() {
        // Sunday 29 March 2026 has 23 hours in Rome: from 2026-03-28T23:00Z (CET) to 2026-03-29T22:00Z (CEST).
        Clock lateThatSunday = Clock.fixed(Instant.parse("2026-03-29T21:59:30Z"), ZoneOffset.UTC);
        List<Day> days = ActivityTimeline.group(List.of(entry("2026-03-29T21:59:00Z"), entry("2026-03-28T23:00:00Z"),
                entry("2026-03-28T22:59:00Z")), ROME, lateThatSunday);

        assertThat(days).extracting(Day::date).containsExactly(LocalDate.of(2026, 3, 29), LocalDate.of(2026, 3, 28));
        assertThat(days).extracting(Day::labelKey).containsExactly("admin.activity.day.today",
                "admin.activity.day.yesterday");
        assertThat(instants(days.get(0))).containsExactly("2026-03-29T21:59:00Z", "2026-03-28T23:00:00Z");
        assertThat(instants(days.get(1))).containsExactly("2026-03-28T22:59:00Z");
    }

    @Test
    void ordersTheDaysAndTheEntriesNewestFirstKeepingTiesInTheirOrder() {
        ActivityView first = entry("2026-11-13T07:00:00Z", AuditAction.USER_ENABLED);
        ActivityView second = entry("2026-11-13T07:00:00Z", AuditAction.USER_DISABLED);
        List<Day> days = ActivityTimeline.group(List.of(entry("2026-11-12T08:00:00Z"), entry("2026-11-13T06:00:00Z"),
                first, entry("2026-11-13T08:30:00Z"), second, entry("2026-11-12T20:00:00Z")), ROME, NOW);

        assertThat(days).hasSize(2);
        assertThat(instants(days.get(0))).containsExactly("2026-11-13T08:30:00Z", "2026-11-13T07:00:00Z",
                "2026-11-13T07:00:00Z", "2026-11-13T06:00:00Z");
        assertThat(days.get(0).items().get(1).activity()).isSameAs(first);
        assertThat(days.get(0).items().get(2).activity()).isSameAs(second);
        assertThat(instants(days.get(1))).containsExactly("2026-11-12T20:00:00Z", "2026-11-12T08:00:00Z");
    }

    @Test
    void theDayEndsAtLocalMidnightNotAtUtcMidnight() {
        // 23:30 UTC on the 11th is 00:30 on the 12th in Rome (yesterday) and 20:30 on the 11th in Buenos Aires.
        List<ActivityView> late = List.of(entry("2026-11-11T23:30:00Z"));

        Day rome = ActivityTimeline.group(late, ROME, NOW).get(0);
        assertThat(rome.date()).isEqualTo(LocalDate.of(2026, 11, 12));
        assertThat(rome.labelKey()).isEqualTo("admin.activity.day.yesterday");

        Day buenosAires = ActivityTimeline.group(late, BUENOS_AIRES, NOW).get(0);
        assertThat(buenosAires.date()).isEqualTo(LocalDate.of(2026, 11, 11));
        assertThat(buenosAires.labelKey()).isNull();
    }

    @Test
    void todayIsTheViewersToday() {
        // 01:30 UTC on the 13th: already the 13th in Rome, still the 12th in Buenos Aires.
        Clock earlyMorning = Clock.fixed(Instant.parse("2026-11-13T01:30:00Z"), ZoneOffset.UTC);
        List<ActivityView> entries = List.of(entry("2026-11-13T00:30:00Z"), entry("2026-11-12T22:30:00Z"));

        assertThat(ActivityTimeline.group(entries, ROME, earlyMorning)).extracting(Day::labelKey)
                .containsExactly("admin.activity.day.today", "admin.activity.day.yesterday");
        assertThat(ActivityTimeline.group(entries, BUENOS_AIRES, earlyMorning)).extracting(Day::labelKey)
                .containsExactly("admin.activity.day.today");
    }

    @Test
    void noEntriesMeansNoDays() {
        assertThat(ActivityTimeline.group(List.of(), ROME, NOW)).isEmpty();
    }

    @Test
    void everyActionHasTheIconOfItsFamily() {
        assertThat(Icon.of(AuditAction.INVITATION_ISSUED)).isEqualTo(Icon.INVITATION);
        assertThat(Icon.of(AuditAction.INVITATION_REVOKED)).isEqualTo(Icon.INVITATION);
        assertThat(Icon.of(AuditAction.INVITATION_USED)).isEqualTo(Icon.INVITATION);
        assertThat(Icon.of(AuditAction.INVITATION_SHARED)).isEqualTo(Icon.SHARED);
        assertThat(Icon.of(AuditAction.RESET_ISSUED)).isEqualTo(Icon.PASSWORD);
        assertThat(Icon.of(AuditAction.RESET_REVOKED)).isEqualTo(Icon.PASSWORD);
        assertThat(Icon.of(AuditAction.RESET_USED)).isEqualTo(Icon.PASSWORD);
        assertThat(Icon.of(AuditAction.RESET_REQUESTED)).isEqualTo(Icon.PASSWORD);
        assertThat(Icon.of(AuditAction.RESET_EMAIL_SENT)).isEqualTo(Icon.PASSWORD);
        assertThat(Icon.of(AuditAction.USER_ENABLED)).isEqualTo(Icon.ACCOUNT_ENABLED);
        assertThat(Icon.of(AuditAction.USER_DISABLED)).isEqualTo(Icon.ACCOUNT_DISABLED);
        assertThat(Icon.of(AuditAction.REQUEST_RECEIVED)).isEqualTo(Icon.REQUEST);
        assertThat(Arrays.stream(AuditAction.values()).map(Icon::of)).doesNotContainNull();
    }

    @Test
    void eachItemCarriesTheIconOfItsAction() {
        Day day = ActivityTimeline.group(List.of(entry("2026-11-13T08:00:00Z", AuditAction.REQUEST_RECEIVED)),
                ROME, NOW).get(0);

        assertThat(day.items().get(0).icon()).isEqualTo(Icon.REQUEST);
    }
}
