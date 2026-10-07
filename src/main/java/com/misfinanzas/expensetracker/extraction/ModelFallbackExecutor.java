package com.misfinanzas.expensetracker.extraction;

import org.slf4j.Logger;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Shared resilience for the vision adapters: walks a model chain, moving to
 * the next model after a short pause on a transient failure (HTTP
 * 429/500/502/503/504 or a connect/read timeout), retries the whole chain up
 * to {@code maxRetries} times after a backoff (or the capped Retry-After), and
 * starts no new attempt once the retry window elapsed. Any other error, or
 * the last transient one when nothing is left to try, propagates unchanged so
 * the adapter logs its single final warning.
 *
 * <p>Logs carry only the provider, model, attempt number and HTTP status:
 * never keys, image bytes or response bodies.
 */
final class ModelFallbackExecutor {

    static final long FALLBACK_PAUSE_MILLIS = 300;
    static final long BASE_BACKOFF_MILLIS = 1_000;
    static final long MAX_JITTER_MILLIS = 250;
    static final long MAX_RETRY_AFTER_MILLIS = 5_000;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 500, 502, 503, 504);

    /** Blocks the calling thread; injectable so tests never actually sleep. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final String provider;
    private final Logger log;
    private final List<String> models;
    private final int maxRetries;
    private final long retryWindowMillis;
    private final Sleeper sleeper;
    private final DoubleSupplier jitter;
    private final LongSupplier clockMillis;

    ModelFallbackExecutor(String provider, Logger log, List<String> models, int maxRetries, Duration retryWindow,
                          Sleeper sleeper, DoubleSupplier jitter, LongSupplier clockMillis) {
        if (models.isEmpty()) {
            throw new IllegalArgumentException("At least one model is required");
        }
        this.provider = provider;
        this.log = log;
        this.models = List.copyOf(models);
        this.maxRetries = Math.max(0, maxRetries);
        this.retryWindowMillis = retryWindow.toMillis();
        this.sleeper = sleeper;
        this.jitter = jitter;
        this.clockMillis = clockMillis;
    }

    List<String> models() {
        return models;
    }

    /** Runs {@code call} with each model in turn until one answers. */
    <T> T execute(Function<String, T> call) {
        long start = clockMillis.getAsLong();
        int attempt = 0;
        for (int pass = 0; ; pass++) {
            for (int index = 0; index < models.size(); index++) {
                String current = models.get(index);
                attempt++;
                RuntimeException failure;
                HttpHeaders failureHeaders = null;
                try {
                    T result = call.apply(current);
                    log.info("{} model {} answered on attempt {}", provider, current, attempt);
                    return result;
                } catch (RestClientResponseException e) {
                    int status = e.getStatusCode().value();
                    if (!RETRYABLE_STATUSES.contains(status)) {
                        throw e;
                    }
                    log.info("{} model {} failed on attempt {} with HTTP {}", provider, current, attempt, status);
                    failure = e;
                    failureHeaders = e.getResponseHeaders();
                } catch (ResourceAccessException e) {
                    if (!isTimeout(e)) {
                        throw e;
                    }
                    log.info("{} model {} timed out on attempt {}", provider, current, attempt);
                    failure = e;
                }

                boolean nextModel = index < models.size() - 1;
                if (!nextModel && pass >= maxRetries) {
                    throw failure;
                }
                long remaining = retryWindowMillis - (clockMillis.getAsLong() - start);
                if (remaining <= 0) {
                    log.info("{} retry window of {} ms exhausted after {} attempts", provider, retryWindowMillis,
                            attempt);
                    throw failure;
                }
                long delay = Math.min(nextModel ? FALLBACK_PAUSE_MILLIS : retryDelay(pass + 1, failureHeaders),
                        remaining);
                if (nextModel) {
                    log.info("Falling back to {} model {} in {} ms", provider, models.get(index + 1), delay);
                } else {
                    log.info("Every {} model failed, retrying the chain in {} ms", provider, delay);
                }
                sleepOrRethrow(delay, failure);
            }
        }
    }

    long retryDelay(int retry, HttpHeaders headers) {
        String retryAfter = headers != null ? headers.getFirst(HttpHeaders.RETRY_AFTER) : null;
        if (retryAfter != null) {
            try {
                long seconds = Long.parseLong(retryAfter.trim());
                return Math.min(Math.max(seconds, 0) * 1_000, MAX_RETRY_AFTER_MILLIS);
            } catch (NumberFormatException ignored) {
                // HTTP-date form: fall back to exponential backoff.
            }
        }
        long backoff = BASE_BACKOFF_MILLIS << (retry - 1);
        return backoff + (long) (jitter.getAsDouble() * MAX_JITTER_MILLIS);
    }

    private void sleepOrRethrow(long delay, RuntimeException cause) {
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw cause;
        }
    }

    static boolean isTimeout(ResourceAccessException e) {
        for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException || t instanceof ConnectException
                    || t instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /** Primary first, then fallbacks; blanks and duplicates removed. */
    static List<String> chain(String primary, List<String> fallbacks) {
        Set<String> ordered = new LinkedHashSet<>();
        if (primary != null && !primary.isBlank()) {
            ordered.add(primary.trim());
        }
        if (fallbacks != null) {
            fallbacks.stream().map(String::trim).filter(m -> !m.isEmpty()).forEach(ordered::add);
        }
        return List.copyOf(ordered);
    }

    /** Splits a comma-separated model list, dropping blanks. */
    static List<String> parseModelList(String commaSeparated) {
        List<String> models = new ArrayList<>();
        if (commaSeparated != null) {
            for (String part : commaSeparated.split(",")) {
                if (!part.isBlank()) {
                    models.add(part.trim());
                }
            }
        }
        return models;
    }
}
