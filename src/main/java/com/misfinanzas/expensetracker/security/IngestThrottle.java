package com.misfinanzas.expensetracker.security;

import java.time.Clock;
import java.time.Duration;

/**
 * The two limits of the ingest endpoint (spec R17, R19), each with its own {@link SlidingWindowRateLimiter} so
 * their counters never mix: requests per token, and failed authentications per client address. It is a bean of its
 * own, and deliberately not a {@link RateLimiter}, so by-type injection of the shared limiter stays unambiguous.
 */
public final class IngestThrottle {

    static final int TOKEN_LIMIT = 60;
    static final Duration TOKEN_WINDOW = Duration.ofHours(1);
    static final int FAILURE_LIMIT = 20;
    static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);

    private final RateLimiter tokenLimiter;
    private final RateLimiter failureLimiter;

    public IngestThrottle(Clock clock) {
        this.tokenLimiter = new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
        this.failureLimiter = new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
    }

    /** Counts one request of the token; false when it already used up its hour. */
    public boolean allowToken(long tokenId) {
        return tokenLimiter.tryAcquire(tokenKey(tokenId), TOKEN_LIMIT, TOKEN_WINDOW);
    }

    /** Counts one failed authentication of the address; false when it already used up its quarter of an hour. */
    public boolean allowFailure(String clientAddress) {
        return failureLimiter.tryAcquire(failureKey(clientAddress), FAILURE_LIMIT, FAILURE_WINDOW);
    }

    /** True when the address already used up its failures; counts nothing, so a blocked address does not extend its block. */
    public boolean isFailureBlocked(String clientAddress) {
        return failureLimiter.isBlocked(failureKey(clientAddress), FAILURE_LIMIT, FAILURE_WINDOW);
    }

    public void clearToken(long tokenId) {
        tokenLimiter.clear(tokenKey(tokenId));
    }

    public void clearFailures(String clientAddress) {
        failureLimiter.clear(failureKey(clientAddress));
    }

    private static String tokenKey(long tokenId) {
        return "ingest-token:" + tokenId;
    }

    private static String failureKey(String clientAddress) {
        return "ingest-auth-fail:" + clientAddress;
    }
}
