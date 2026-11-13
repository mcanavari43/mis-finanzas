package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.ActivityView;
import com.misfinanzas.expensetracker.domain.AuditAction;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The Activity screen as a timeline: the entries grouped by calendar day in the viewer's zone, newest day and newest
 * entry first, each with the icon of its family. A day starts at local midnight, so an entry at 23:30 UTC belongs to
 * the next day in Europe/Rome. Pure: "today" comes from the given {@link Clock}.
 */
final class ActivityTimeline {

    /** The icon of an entry, one per family of {@link AuditAction}. */
    enum Icon {
        INVITATION, PASSWORD, ACCOUNT_ENABLED, ACCOUNT_DISABLED, REQUEST, SHARED;

        static Icon of(AuditAction action) {
            return switch (action) {
                case INVITATION_ISSUED, INVITATION_REVOKED, INVITATION_USED -> INVITATION;
                case RESET_ISSUED, RESET_REVOKED, RESET_USED, RESET_REQUESTED, RESET_EMAIL_SENT -> PASSWORD;
                case USER_ENABLED -> ACCOUNT_ENABLED;
                case USER_DISABLED -> ACCOUNT_DISABLED;
                case REQUEST_RECEIVED -> REQUEST;
                case INVITATION_SHARED -> SHARED;
            };
        }
    }

    /** One entry of a day. */
    record Item(ActivityView activity, Icon icon) {
    }

    /** Where a day sits from the viewer's today: named (today, yesterday) or printed as a date, with or without the year. */
    enum When {
        TODAY, YESTERDAY, THIS_YEAR, EARLIER_YEAR;

        static When of(LocalDate date, LocalDate today) {
            if (date.equals(today)) {
                return TODAY;
            }
            if (date.equals(today.minusDays(1))) {
                return YESTERDAY;
            }
            return date.getYear() == today.getYear() ? THIS_YEAR : EARLIER_YEAR;
        }
    }

    /**
     * One calendar day in the viewer's zone. Today and yesterday are named ({@link #labelKey()}); any other day is
     * printed as a date with {@link #patternKey()} (with the year when it is not the current one).
     */
    record Day(LocalDate date, When when, List<Item> items) {

        public boolean isToday() {
            return when == When.TODAY;
        }

        /** The message key of "today" or "yesterday"; null for any other day. */
        public String labelKey() {
            return switch (when) {
                case TODAY -> "admin.activity.day.today";
                case YESTERDAY -> "admin.activity.day.yesterday";
                default -> null;
            };
        }

        /** The message key of the date pattern for a day that is not named. */
        public String patternKey() {
            return when == When.EARLIER_YEAR ? "admin.activity.day.patternWithYear" : "admin.activity.day.pattern";
        }
    }

    private ActivityTimeline() {
    }

    static List<Day> group(List<ActivityView> activity, ZoneId zone, Clock clock) {
        LocalDate today = clock.instant().atZone(zone).toLocalDate();
        // Newest first, and a stable sort: entries at the same instant keep the order they came in (newest id
        // first). The insertion-ordered map then keeps the days newest first too.
        Map<LocalDate, List<Item>> byDay = activity.stream()
                .sorted(Comparator.comparing(ActivityView::createdAt).reversed())
                .collect(Collectors.groupingBy(entry -> entry.createdAt().atZone(zone).toLocalDate(),
                        LinkedHashMap::new, Collectors.mapping(entry -> new Item(entry, Icon.of(entry.action())),
                                Collectors.toUnmodifiableList())));
        return byDay.entrySet().stream()
                .map(day -> new Day(day.getKey(), When.of(day.getKey(), today), day.getValue())).toList();
    }
}
