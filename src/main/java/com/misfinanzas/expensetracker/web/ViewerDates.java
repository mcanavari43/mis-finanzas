package com.misfinanzas.expensetracker.web;

import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * Prints instants for one viewer: in their time zone, in their language, and relative to "now" as the injected
 * {@link Clock} says (so tests are deterministic). Templates reach it as the model attribute {@code dateTime}:
 * {@code <time th:datetime="${dateTime.iso(at)}" th:title="${dateTime.absolute(at)}" th:text="${dateTime.format(at)}">}.
 *
 * <p>The rules of {@link #format}: under a minute "now"; under an hour "N min ago"; under 24 hours "N h ago";
 * otherwise "today / yesterday / tomorrow HH:mm" by calendar day in the viewer's zone, and for any other day
 * "d MMM HH:mm" (with the year when it is not the current one). An instant in the future never reads "ago": an
 * expiry shows as "today 18:00", "tomorrow 09:00" or a date. All wording and the date patterns live in the
 * message bundles ({@code date.*}).
 */
public final class ViewerDates {

    private static final DateTimeFormatter CLOCK_TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final Clock clock;
    private final ZoneId zone;
    private final Locale locale;
    private final MessageSource messages;

    public ViewerDates(Clock clock, ZoneId zone, Locale locale, MessageSource messages) {
        this.clock = clock;
        this.zone = zone;
        this.locale = locale;
        this.messages = messages;
    }

    public ZoneId zone() {
        return zone;
    }

    /** The human text; empty for null. */
    public String format(Instant instant) {
        if (instant == null) {
            return "";
        }
        Instant now = clock.instant();
        Duration age = Duration.between(instant, now);
        if (!age.isNegative() && age.compareTo(Duration.ofHours(24)) < 0) {
            if (age.compareTo(Duration.ofMinutes(1)) < 0) {
                return message("date.now");
            }
            if (age.compareTo(Duration.ofHours(1)) < 0) {
                return message("date.minutesAgo", String.valueOf(age.toMinutes()));
            }
            return message("date.hoursAgo", String.valueOf(age.toHours()));
        }
        ZonedDateTime at = instant.atZone(zone);
        ZonedDateTime today = now.atZone(zone);
        String time = CLOCK_TIME.format(at);
        long days = ChronoUnit.DAYS.between(at.toLocalDate(), today.toLocalDate());
        if (days == 0) {
            return message("date.today", time);
        }
        if (days == 1) {
            return message("date.yesterday", time);
        }
        if (days == -1) {
            return message("date.tomorrow", time);
        }
        String pattern = message(at.getYear() == today.getYear() ? "date.pattern" : "date.patternWithYear");
        return DateTimeFormatter.ofPattern(pattern, locale).format(at);
    }

    /** Only the clock time ("HH:mm") in the viewer's zone, for a list already grouped by day; empty for null. */
    public String clock(Instant instant) {
        return instant == null ? "" : CLOCK_TIME.format(instant.atZone(zone));
    }

    /** The ISO-8601 instant for the {@code datetime} attribute of {@code <time>}; empty for null. */
    public String iso(Instant instant) {
        return instant == null ? "" : instant.toString();
    }

    /** The full date and time in the viewer's zone, for a tooltip; empty for null. */
    public String absolute(Instant instant) {
        if (instant == null) {
            return "";
        }
        return DateTimeFormatter.ofPattern(message("date.patternFull"), locale).format(instant.atZone(zone));
    }

    private String message(String code, Object... args) {
        return messages.getMessage(code, args, locale);
    }
}
