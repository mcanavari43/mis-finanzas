package com.misfinanzas.expensetracker.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-memory sliding-window counter driven by a {@link Clock}. Single instance
 * only: state is lost on restart and not shared between nodes.
 *
 * <p>Memory is bounded without ever blocking a key that has no events of its
 * own: when more than {@code maxKeys} keys are tracked, the least recently
 * updated one is evicted. The cost of a flood of distinct keys is therefore
 * that older counters are forgotten, never that new keys are refused. Residual risk: a flood of distinct keys
 * (for example a botnet) can push a still-active counter out early, so a limit is best effort under such an attack;
 * callers that guard different things should keep them in separate instances. Expired
 * keys are also swept (at most once a minute) from both {@link #record} and
 * {@link #isBlocked}, so the table drains on its own when failures stop.
 */
public class SlidingWindowRateLimiter implements RateLimiter {

    public static final int DEFAULT_MAX_KEYS = 10_000;
    private static final Duration SWEEP_EVERY = Duration.ofMinutes(1);

    private static final class Events {
        private final Deque<Instant> times = new ArrayDeque<>();
        private Duration window = Duration.ZERO;
    }

    private final Clock clock;
    private final Map<String, Events> events;
    private Instant nextSweep;

    public SlidingWindowRateLimiter(Clock clock, int maxKeys) {
        this.clock = clock;
        this.events = new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Events> eldest) {
                return size() > maxKeys;
            }
        };
        this.nextSweep = clock.instant().plus(SWEEP_EVERY);
    }

    @Override
    public synchronized boolean isBlocked(String key, int limit, Duration window) {
        sweepIfDue();
        Events entry = events.get(key);
        if (entry == null) {
            return false;
        }
        prune(entry, window);
        return entry.times.size() >= limit;
    }

    @Override
    public synchronized void record(String key, Duration window) {
        sweepIfDue();
        Events entry = events.remove(key); // re-inserted below, so it becomes the most recently updated
        if (entry == null) {
            entry = new Events();
        }
        entry.window = window.compareTo(entry.window) > 0 ? window : entry.window;
        entry.times.addLast(clock.instant());
        events.put(key, entry);
    }

    @Override
    public synchronized boolean tryAcquire(String key, int limit, Duration window) {
        if (isBlocked(key, limit, window)) {
            return false;
        }
        record(key, window);
        return true;
    }

    @Override
    public synchronized void clear(String key) {
        events.remove(key);
    }

    /** Drops every key whose events have all left their window. */
    synchronized void sweep() {
        events.values().removeIf(entry -> {
            prune(entry, entry.window);
            return entry.times.isEmpty();
        });
    }

    synchronized int trackedKeys() {
        return events.size();
    }

    private void sweepIfDue() {
        Instant now = clock.instant();
        if (!now.isBefore(nextSweep)) {
            nextSweep = now.plus(SWEEP_EVERY);
            sweep();
        }
    }

    private void prune(Events entry, Duration window) {
        Instant cutoff = clock.instant().minus(window);
        while (!entry.times.isEmpty() && !entry.times.peekFirst().isAfter(cutoff)) {
            entry.times.removeFirst();
        }
    }
}
