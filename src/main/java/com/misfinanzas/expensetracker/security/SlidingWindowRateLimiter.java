package com.misfinanzas.expensetracker.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-memory sliding-window counter driven by a {@link Clock}. Single instance
 * only: state is lost on restart and not shared between nodes.
 *
 * <p>Memory is bounded: once {@code maxKeys} keys are tracked, a key that is
 * not tracked yet counts as blocked and is not recorded (fail closed), so a
 * flood of distinct keys cannot grow the table without limit. Stale keys are
 * swept at most once a minute, piggybacking on {@link #record}.
 */
public class SlidingWindowRateLimiter implements RateLimiter {

    public static final int DEFAULT_MAX_KEYS = 10_000;
    private static final Duration SWEEP_EVERY = Duration.ofMinutes(1);

    private static final class Events {
        private final Deque<Instant> times = new ArrayDeque<>();
        private Duration window = Duration.ZERO;
    }

    private final Clock clock;
    private final int maxKeys;
    private final ConcurrentMap<String, Events> events = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> nextSweep;

    public SlidingWindowRateLimiter(Clock clock, int maxKeys) {
        this.clock = clock;
        this.maxKeys = maxKeys;
        this.nextSweep = new AtomicReference<>(clock.instant().plus(SWEEP_EVERY));
    }

    @Override
    public boolean isBlocked(String key, int limit, Duration window) {
        Events entry = events.get(key);
        if (entry == null) {
            return events.size() >= maxKeys;
        }
        synchronized (entry) {
            prune(entry, window);
            return entry.times.size() >= limit;
        }
    }

    @Override
    public void record(String key, Duration window) {
        Instant now = clock.instant();
        Instant due = nextSweep.get();
        if (!now.isBefore(due) && nextSweep.compareAndSet(due, now.plus(SWEEP_EVERY))) {
            sweep();
        }
        Events entry = events.get(key);
        if (entry == null) {
            if (events.size() >= maxKeys) {
                return;
            }
            entry = events.computeIfAbsent(key, k -> new Events());
        }
        synchronized (entry) {
            entry.window = window.compareTo(entry.window) > 0 ? window : entry.window;
            entry.times.addLast(now);
        }
    }

    @Override
    public void clear(String key) {
        events.remove(key);
    }

    /** Drops every key whose events have all left their window. */
    void sweep() {
        events.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                prune(e.getValue(), e.getValue().window);
                return e.getValue().times.isEmpty();
            }
        });
    }

    int trackedKeys() {
        return events.size();
    }

    private void prune(Events entry, Duration window) {
        Instant cutoff = clock.instant().minus(window);
        while (!entry.times.isEmpty() && !entry.times.peekFirst().isAfter(cutoff)) {
            entry.times.removeFirst();
        }
    }
}
