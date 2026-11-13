package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class IngestThrottleTest {

    /** A clock the test moves by hand. */
    private static final class Ticking extends Clock {
        private Instant now = Instant.parse("2026-11-12T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }
    }

    private final Ticking clock = new Ticking();
    private final IngestThrottle throttle = new IngestThrottle(clock);

    @Test
    void aTokenGetsSixtyRequestsAnHour() {
        for (int i = 0; i < 60; i++) {
            assertThat(throttle.allowToken(7)).as("request " + (i + 1)).isTrue();
        }
        assertThat(throttle.allowToken(7)).isFalse();
        assertThat(throttle.allowToken(8)).as("another token").isTrue();

        clock.advance(Duration.ofHours(1).plusSeconds(1));

        assertThat(throttle.allowToken(7)).isTrue();
    }

    @Test
    void isFailureBlockedReadsTheBudgetWithoutSpendingIt() {
        for (int i = 0; i < 19; i++) {
            throttle.allowFailure("10.0.0.1");
        }
        assertThat(throttle.isFailureBlocked("10.0.0.1")).isFalse();
        assertThat(throttle.isFailureBlocked("10.0.0.1")).as("asking twice changes nothing").isFalse();

        throttle.allowFailure("10.0.0.1");

        assertThat(throttle.isFailureBlocked("10.0.0.1")).isTrue();
        assertThat(throttle.isFailureBlocked("10.0.0.2")).isFalse();
    }

    @Test
    void anAddressGetsTwentyFailuresInFifteenMinutes() {
        for (int i = 0; i < 20; i++) {
            assertThat(throttle.allowFailure("10.0.0.1")).as("failure " + (i + 1)).isTrue();
        }
        assertThat(throttle.allowFailure("10.0.0.1")).isFalse();
        assertThat(throttle.allowFailure("10.0.0.2")).as("another address").isTrue();

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));

        assertThat(throttle.allowFailure("10.0.0.1")).isTrue();
    }

    @Test
    void theTwoCountersAreIndependent() {
        for (int i = 0; i < 20; i++) {
            throttle.allowFailure("10.0.0.1");
        }

        assertThat(throttle.allowToken(1)).isTrue();
    }

    @Test
    void bothCountersCanBeCleared() {
        for (int i = 0; i < 60; i++) {
            throttle.allowToken(7);
        }
        for (int i = 0; i < 20; i++) {
            throttle.allowFailure("10.0.0.1");
        }

        throttle.clearToken(7);
        throttle.clearFailures("10.0.0.1");

        assertThat(throttle.allowToken(7)).isTrue();
        assertThat(throttle.allowFailure("10.0.0.1")).isTrue();
    }

    @Test
    void itIsNotTheSharedRateLimiter() {
        assertThat(RateLimiter.class.isAssignableFrom(IngestThrottle.class)).isFalse();
    }
}
