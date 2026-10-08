package com.misfinanzas.expensetracker.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;

/**
 * Pins the application clock to {@link #TODAY} so every "current month"
 * computation in a test is deterministic. Import it with
 * {@code @Import(PinnedClockConfig.class)}; it wins over the system clock bean.
 */
@TestConfiguration
public class PinnedClockConfig {

    public static final ZoneId ZONE = ZoneId.of("Europe/Madrid");
    public static final LocalDate TODAY = LocalDate.of(2026, 10, 7);
    public static final YearMonth CURRENT_MONTH = YearMonth.from(TODAY);

    public static Clock clockAt(LocalDate date) {
        return Clock.fixed(date.atTime(10, 0).atZone(ZONE).toInstant(), ZONE);
    }

    public static Clock clockAt(Instant instant) {
        return Clock.fixed(instant, ZONE);
    }

    @Bean
    @Primary
    public Clock pinnedClock() {
        return clockAt(TODAY);
    }
}
