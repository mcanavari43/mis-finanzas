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
    void aKeyWithoutEventsIsNeverBlockedEvenWhenTheTableIsFull() {
        SlidingWindowRateLimiter small = new SlidingWindowRateLimiter(clock, 3);
        for (int i = 0; i < 50; i++) {
            small.record("attacker-" + i, WINDOW);
        }

        assertThat(small.isBlocked("legitimate", 1, WINDOW)).isFalse();
        assertThat(small.trackedKeys()).isEqualTo(3); // memory stays bounded
    }

    @Test
    void aFloodEvictsTheLeastRecentlyUpdatedKeysAndKeepsTheRecentOnes() {
        SlidingWindowRateLimiter small = new SlidingWindowRateLimiter(clock, 3);
        small.record("a", WINDOW);
        small.record("b", WINDOW);
        small.record("c", WINDOW);
        small.record("a", WINDOW); // a is now the most recently updated

        small.record("d", WINDOW); // evicts b, the least recently updated

        assertThat(small.isBlocked("a", 2, WINDOW)).isTrue();
        assertThat(small.isBlocked("b", 1, WINDOW)).isFalse();
        assertThat(small.isBlocked("c", 1, WINDOW)).isTrue();
        assertThat(small.isBlocked("d", 1, WINDOW)).isTrue();
    }

    @Test
    void checkingAKeySweepsExpiredEntriesEvenWithoutNewFailures() {
        record("old-1", 1);
        record("old-2", 1);
        clock.advance(Duration.ofMinutes(20));

        limiter.isBlocked("anything", 5, WINDOW);

        assertThat(limiter.trackedKeys()).isZero();
    }

    @Test
    void theDefaultBoundHoldsUnderAHugeFlood() {
        SlidingWindowRateLimiter bounded = new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
        for (int i = 0; i < 25_000; i++) {
            bounded.record("k" + i, WINDOW);
        }

        assertThat(bounded.trackedKeys()).isEqualTo(SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
    }

    @Test
    void tryAcquireAllowsUpToTheLimitAndThenRefuses() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("upload:1", 3, WINDOW)).isTrue();
        }

        assertThat(limiter.tryAcquire("upload:1", 3, WINDOW)).isFalse();
        assertThat(limiter.tryAcquire("upload:2", 3, WINDOW)).isTrue();
    }

    @Test
    void tryAcquireDoesNotCountARefusedAttempt() {
        limiter.tryAcquire("k", 1, WINDOW);
        clock.advance(WINDOW.minusSeconds(1));
        assertThat(limiter.tryAcquire("k", 1, WINDOW)).isFalse();

        clock.advance(Duration.ofSeconds(2));

        assertThat(limiter.tryAcquire("k", 1, WINDOW)).isTrue();
    }
}
