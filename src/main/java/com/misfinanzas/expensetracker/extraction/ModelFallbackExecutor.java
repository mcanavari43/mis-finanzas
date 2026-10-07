package com.misfinanzas.expensetracker.extraction;

import org.slf4j.Logger;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Shared resilience for the vision adapters. Each failure is classified:
 * <ul>
 *   <li><b>Invalid key</b> (HTTP 401): fail fast, every model would fail.</li>
 *   <li><b>Model-specific</b> (HTTP 400/402/403/404, e.g. a retired model ID,
 *       or an unusable reply, {@link ModelResponseException}): move to the
 *       next model; that model is not retried.</li>
 *   <li><b>Transient</b> (HTTP 429 or 5xx, connect/read timeout): move to the
 *       next model; once the chain is exhausted, retry the models that failed
 *       transiently up to {@link RetryPolicy#maxRetries()} times after a
 *       backoff (or the capped Retry-After).</li>
 *   <li>Anything else: fail fast.</li>
 * </ul>
 * No attempt starts unless the retry window still holds the connect timeout
 * plus {@link RetryPolicy#MIN_READ_BUDGET}; the first attempt always runs.
 * The last failure propagates so the adapter logs its single final warning.
 *
 * <p>Logs carry only the provider, model, attempt number and HTTP status:
 * never keys, image bytes or response bodies.
 */
final class ModelFallbackExecutor {

    static final long FALLBACK_PAUSE_MILLIS = 300;
    static final long BASE_BACKOFF_MILLIS = 1_000;
    static final long MAX_JITTER_MILLIS = 250;
    static final long MAX_RETRY_AFTER_MILLIS = 5_000;
    private static final Set<Integer> MODEL_SPECIFIC_STATUSES = Set.of(400, 402, 403, 404);

    /** Blocks the calling thread; injectable so tests never actually sleep. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private enum Kind { TRANSIENT, MODEL_SPECIFIC }

    private final String provider;
    private final Logger log;
    private final List<String> models;
    private final RetryPolicy policy;
    private final Sleeper sleeper;
    private final DoubleSupplier jitter;
    private final LongSupplier clockMillis;

    ModelFallbackExecutor(String provider, Logger log, List<String> models, RetryPolicy policy,
                          Sleeper sleeper, DoubleSupplier jitter, LongSupplier clockMillis) {
        if (models.isEmpty()) {
            throw new IllegalArgumentException("At least one model is required");
        }
        this.provider = provider;
        this.log = log;
        this.models = List.copyOf(models);
        this.policy = policy;
        this.sleeper = sleeper;
        this.jitter = jitter;
        this.clockMillis = clockMillis;
    }

    List<String> models() {
        return models;
    }

    /** Runs {@code call} with each model in turn until one returns a usable result. */
    <T> T execute(Function<String, T> call) {
        long deadline = clockMillis.getAsLong() + policy.retryWindow().toMillis();
        Set<String> retired = new HashSet<>();
        int attempt = 0;
        RuntimeException lastFailure = null;
        HttpHeaders lastHeaders = null;
        for (int pass = 0; ; pass++) {
            List<String> passModels = models.stream().filter(m -> !retired.contains(m)).toList();
            for (int index = 0; index < passModels.size(); index++) {
                String current = passModels.get(index);
                if (attempt > 0 && !fitsInWindow(deadline, 0)) {
                    log.info("{} retry window exhausted after {} attempts", provider, attempt);
                    throw lastFailure;
                }
                attempt++;
                RuntimeException failure;
                Kind kind;
                HttpHeaders headers = null;
                try {
                    T result = call.apply(current);
                    log.info("{} model {} answered on attempt {}", provider, current, attempt);
                    return result;
                } catch (RestClientResponseException e) {
                    int status = e.getStatusCode().value();
                    if (status == 401) {
                        log.warn("{} rejected the API key (HTTP 401): invalid API key, not trying other models",
                                provider);
                        throw e;
                    }
                    if (status == 429 || e.getStatusCode().is5xxServerError()) {
                        kind = Kind.TRANSIENT;
                    } else if (MODEL_SPECIFIC_STATUSES.contains(status)) {
                        kind = Kind.MODEL_SPECIFIC;
                    } else {
                        throw e;
                    }
                    log.info("{} model {} failed on attempt {} with HTTP {}", provider, current, attempt, status);
                    failure = e;
                    headers = e.getResponseHeaders();
                } catch (ResourceAccessException e) {
                    if (!isTimeout(e)) {
                        throw e;
                    }
                    log.info("{} model {} timed out on attempt {}", provider, current, attempt);
                    failure = e;
                    kind = Kind.TRANSIENT;
                } catch (ModelResponseException e) {
                    log.info("{} model {} gave an unusable reply on attempt {} ({})", provider, current, attempt,
                            e.getMessage());
                    failure = e;
                    kind = Kind.MODEL_SPECIFIC;
                }
                if (kind == Kind.MODEL_SPECIFIC) {
                    retired.add(current);
                }
                lastFailure = failure;
                lastHeaders = headers;

                if (index < passModels.size() - 1) {
                    pause(deadline, FALLBACK_PAUSE_MILLIS, failure, attempt);
                    log.info("Falling back to {} model {}", provider, passModels.get(index + 1));
                }
            }
            boolean anyLeft = models.stream().anyMatch(m -> !retired.contains(m));
            if (pass >= policy.maxRetries() || !anyLeft) {
                throw lastFailure;
            }
            long delay = retryDelay(pass + 1, lastHeaders);
            pause(deadline, delay, lastFailure, attempt);
            log.info("Every {} model failed, retrying the chain after {} ms", provider, delay);
        }
    }

    /** Sleeps unless the next attempt would no longer fit in the window, in which case it gives up. */
    private void pause(long deadline, long delay, RuntimeException failure, int attempt) {
        if (!fitsInWindow(deadline, delay)) {
            log.info("{} retry window exhausted after {} attempts", provider, attempt);
            throw failure;
        }
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure;
        }
    }

    private boolean fitsInWindow(long deadline, long delayMillis) {
        long startAt = clockMillis.getAsLong() + delayMillis;
        return deadline - startAt >= policy.attemptBudgetMillis();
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
