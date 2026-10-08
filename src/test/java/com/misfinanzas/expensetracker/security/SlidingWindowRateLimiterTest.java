package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class SlidingWindowRateLimiterTest {

    private static final Duration WINDOW = Duration.ofMinutes(15);

    /** A clock the test moves by hand. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-09T10:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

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
    }

    private final MutableClock clock = new MutableClock();
    private final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter(clock, 10_000);

    private void record(String key, int times) {
        for (int i = 0; i < times; i++) {
            limiter.record(key, WINDOW);
        }
    }

    @Test
    void isBlockedOnlyOnceTheLimitIsReached() {
        record("k", 4);
        assertThat(limiter.isBlocked("k", 5, WINDOW)).isFalse();

        record("k", 1);
        assertThat(limiter.isBlocked("k", 5, WINDOW)).isTrue();
    }

    @Test
    void eventsLeaveTheWindowOneByOne() {
        limiter.record("k", WINDOW);
        clock.advance(Duration.ofMinutes(10));
        record("k", 4);
        assertThat(limiter.isBlocked("k", 5, WINDOW)).isTrue();

        clock.advance(Duration.ofMinutes(6)); // the first event is now 16 minutes old, the others 6
        assertThat(limiter.isBlocked("k", 5, WINDOW)).isFalse();
        limiter.record("k", WINDOW);
        assertThat(limiter.isBlocked("k", 5, WINDOW)).isTrue();

        clock.advance(Duration.ofMinutes(10)); // everything is older than 15 minutes
        assertThat(limiter.isBlocked("k", 5, WINDOW)).isFalse();
    }

    @Test
    void keysAreIndependentAndClearForgetsOnlyThatKey() {
        record("a", 5);
        record("b", 5);

        limiter.clear("a");

        assertThat(limiter.isBlocked("a", 5, WINDOW)).isFalse();
        assertThat(limiter.isBlocked("b", 5, WINDOW)).isTrue();
    }

    @Test
    void sweepDropsKeysWhoseEventsAreAllExpired() {
        record("old", 1);
        clock.advance(Duration.ofMinutes(14));
        record("fresh", 1);
        assertThat(limiter.trackedKeys()).isEqualTo(2);

        clock.advance(Duration.ofMinutes(2));
        limiter.sweep();

        assertThat(limiter.trackedKeys()).isEqualTo(1);
        record("fresh", 4);
        assertThat(limiter.isBlocked("fresh", 5, WINDOW)).isTrue();
    }

    @Test
    void recordingSweepsStaleKeysOnItsOwnAfterAMinute() {
        record("old", 1);
        clock.advance(Duration.ofMinutes(20));

        limiter.record("new", WINDOW);

        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    @Test
    void aNewKeyFailsClosedWhenTheTableIsFullButKnownKeysKeepWorking() {
        SlidingWindowRateLimiter small = new SlidingWindowRateLimiter(clock, 3);
        for (String key : new String[]{"a", "b", "c"}) {
            small.record(key, WINDOW);
        }

        assertThat(small.isBlocked("brand-new", 5, WINDOW)).isTrue();
        small.record("brand-new", WINDOW);
        assertThat(small.trackedKeys()).isEqualTo(3);
        assertThat(small.isBlocked("a", 5, WINDOW)).isFalse();
        small.record("a", WINDOW);
        assertThat(small.isBlocked("a", 2, WINDOW)).isTrue();
    }
}
