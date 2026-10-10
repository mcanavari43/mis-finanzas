package com.misfinanzas.expensetracker.security;

import java.time.Duration;

/** Counts events per key over a sliding window. Callers pick the limit and the window. */
public interface RateLimiter {

    /** True when {@code key} already has {@code limit} or more events inside the window. */
    boolean isBlocked(String key, int limit, Duration window);

    /** Records one event for {@code key}; it counts until {@code window} has passed. */
    void record(String key, Duration window);

    /**
     * Atomically records an event when {@code key} is under {@code limit}; returns false
     * (and records nothing) when it is already at the limit.
     */
    boolean tryAcquire(String key, int limit, Duration window);

    /** Forgets every event of {@code key}. */
    void clear(String key);
}
