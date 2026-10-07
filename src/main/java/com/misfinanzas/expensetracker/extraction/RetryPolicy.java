package com.misfinanzas.expensetracker.extraction;

import java.time.Duration;

/**
 * Resilience tunables shared by the vision adapters.
 *
 * <p>No attempt starts unless at least {@code connectTimeout} plus
 * {@link #MIN_READ_BUDGET} remain in the retry window, so the worst-case
 * extraction time is bounded by {@code retryWindow + readTimeout - MIN_READ_BUDGET}
 * (25s + 20s - 5s = 40s with the defaults).
 *
 * @param maxRetries extra passes over the whole model chain, only after transient failures
 * @param retryWindow no attempt starts once it could not fit inside this window
 * @param connectTimeout the HTTP connect timeout of the adapter's client
 */
public record RetryPolicy(int maxRetries, Duration retryWindow, Duration connectTimeout) {

    public static final int DEFAULT_MAX_RETRIES = 1;
    public static final Duration DEFAULT_RETRY_WINDOW = Duration.ofSeconds(25);
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(20);
    /** Smallest read time worth starting an attempt for. */
    public static final Duration MIN_READ_BUDGET = Duration.ofSeconds(5);

    public RetryPolicy {
        maxRetries = Math.max(0, maxRetries);
    }

    public static RetryPolicy defaults() {
        return new RetryPolicy(DEFAULT_MAX_RETRIES, DEFAULT_RETRY_WINDOW, DEFAULT_CONNECT_TIMEOUT);
    }

    /** A single attempt, for adapters without a fallback chain. */
    public static RetryPolicy singleAttempt() {
        return new RetryPolicy(0, Duration.ofMinutes(5), DEFAULT_CONNECT_TIMEOUT);
    }

    /** Time an attempt needs left in the window before it may start. */
    long attemptBudgetMillis() {
        return connectTimeout.plus(MIN_READ_BUDGET).toMillis();
    }
}
