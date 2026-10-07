package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Google Gemini vision adapter behind {@link ReceiptExtractor}, calling the
 * {@code models/{model}:generateContent} REST endpoint.
 *
 * <p>The photo is sent as {@code inline_data} (base64 plus its real mime
 * type) and {@code generationConfig.responseMimeType=application/json} with a
 * JSON schema constrains the reply to the same payload the Claude adapter
 * asks for (see {@link ExtractionPayload}).
 *
 * <p>The API key ({@code gemini.api-key} / {@code GEMINI_API_KEY}) travels
 * only in the {@code x-goog-api-key} header, never in the URL, so it cannot
 * leak into access or error logs. It is optional: when blank the app still
 * starts, a warning is logged, and every extraction returns
 * {@link ExtractionResult#unreadable()}.
 *
 * <p>Registered by {@code ReceiptExtractorConfig}; it is the default provider.
 */
public class GeminiReceiptExtractor implements ReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(GeminiReceiptExtractor.class);

    static final String BASE_URL = "https://generativelanguage.googleapis.com";
    static final String GENERATE_CONTENT_PATH = "/v1beta/models/{model}:generateContent";
    /**
     * Stable, vision-capable Flash model with a free tier. Overridable via
     * {@code gemini.model} / {@code GEMINI_MODEL}.
     */
    public static final String DEFAULT_MODEL = "gemini-3.8-flash";
    static final double READABLE_CONFIDENCE_THRESHOLD = ExtractionPayload.READABLE_CONFIDENCE_THRESHOLD;
    private static final String FINISH_REASON_STOP = "STOP";

    private static final Map<String, Object> RESPONSE_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "merchant", Map.of("type", "string"),
                    "total", Map.of("type", "string", "description", "Decimal amount, e.g. 42.50"),
                    "date", Map.of("type", "string", "description", "ISO date yyyy-MM-dd"),
                    "category", Map.of("type", "string"),
                    "currency", Map.of("type", "string", "description", "ISO 4217 code"),
                    "confidence", Map.of("type", "number", "minimum", 0, "maximum", 1)),
            "required", List.of("confidence"));

    /** Overridable via {@code gemini.max-retries} / {@code GEMINI_MAX_RETRIES}. */
    public static final int DEFAULT_MAX_RETRIES = 3;
    static final long BASE_BACKOFF_MILLIS = 1_000;
    static final long MAX_JITTER_MILLIS = 250;
    static final long MAX_RETRY_AFTER_MILLIS = 5_000;
    /** Upper bound on the summed retry waits, so an upload request never hangs for long. */
    static final long MAX_TOTAL_WAIT_MILLIS = 12_000;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 500, 503, 504);

    /** Blocks the calling thread; injectable so tests never actually sleep. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String model;
    private final boolean apiKeyConfigured;
    private final int maxRetries;
    private final Sleeper sleeper;
    private final DoubleSupplier jitter;

    public GeminiReceiptExtractor(RestClient.Builder restClientBuilder,
                                  ObjectMapper objectMapper,
                                  String apiKey,
                                  String model,
                                  int maxRetries) {
        this(restClientBuilder, objectMapper, apiKey, model, maxRetries, Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble());
    }

    GeminiReceiptExtractor(RestClient.Builder restClientBuilder,
                           ObjectMapper objectMapper,
                           String apiKey,
                           String model,
                           int maxRetries,
                           Sleeper sleeper,
                           DoubleSupplier jitter) {
        this.objectMapper = objectMapper;
        this.model = model;
        this.maxRetries = Math.max(0, maxRetries);
        this.sleeper = sleeper;
        this.jitter = jitter;
        this.apiKeyConfigured = apiKey != null && !apiKey.isBlank();
        if (!apiKeyConfigured) {
            log.warn("gemini.api-key (GEMINI_API_KEY) is not set: receipt extraction is disabled and "
                    + "every upload will fall back to manual entry");
        }
        RestClient.Builder builder = restClientBuilder.baseUrl(BASE_URL);
        if (apiKeyConfigured) {
            builder.defaultHeader("x-goog-api-key", apiKey);
        }
        this.restClient = builder.build();
    }

    @Override
    public ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories) {
        if (!apiKeyConfigured) {
            log.warn("Receipt extraction skipped: no Gemini API key configured (set GEMINI_API_KEY)");
            return ExtractionResult.unreadable();
        }
        if (!ReceiptExtractor.isSupportedMediaType(mediaType)) {
            log.warn("Receipt extraction skipped: unsupported media type {}", mediaType);
            return ExtractionResult.unreadable();
        }
        try {
            GenerateContentResponse response = callWithRetry(
                    buildRequestBody(image, ReceiptExtractor.normalizeMediaType(mediaType), knownCategories));

            ExtractionPayload payload = parsePayload(response);
            if (!payload.isReadable()) {
                log.info("Receipt extraction confidence {} below threshold {}, falling back to manual entry",
                        payload.confidenceOrZero(), READABLE_CONFIDENCE_THRESHOLD);
                return ExtractionResult.unreadable();
            }
            return payload.toReadableResult();
        } catch (RestClientResponseException e) {
            // Status only: never the key, the image bytes, or the response body.
            log.warn("Receipt extraction failed: Gemini API returned HTTP {}", e.getStatusCode().value());
            return ExtractionResult.unreadable();
        } catch (RestClientException e) {
            log.warn("Receipt extraction failed: could not call Gemini API ({}: {})",
                    e.getClass().getSimpleName(), e.getMessage());
            return ExtractionResult.unreadable();
        } catch (IllegalStateException | NumberFormatException | DateTimeParseException e) {
            log.warn("Receipt extraction failed: could not parse Gemini response ({}: {})",
                    e.getClass().getSimpleName(), e.getMessage());
            return ExtractionResult.unreadable();
        } catch (RuntimeException e) {
            log.warn("Receipt extraction failed unexpectedly ({})", e.getClass().getSimpleName(), e);
            return ExtractionResult.unreadable();
        }
    }

    /**
     * Calls generateContent, retrying transient failures (HTTP 429/500/503/504
     * and connect/read timeouts) with exponential backoff (~1s, 2s, 4s plus
     * jitter) or the server's Retry-After (capped). Other errors, or the last
     * failure once retries or the wait budget run out, propagate unchanged.
     */
    private GenerateContentResponse callWithRetry(Map<String, Object> body) {
        long totalWaited = 0;
        for (int attempt = 1; ; attempt++) {
            try {
                return restClient.post()
                        .uri(GENERATE_CONTENT_PATH, model)
                        .body(body)
                        .retrieve()
                        .body(GenerateContentResponse.class);
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                if (!RETRYABLE_STATUSES.contains(status) || attempt > maxRetries) {
                    throw e;
                }
                long delay = Math.min(retryDelay(attempt, e.getResponseHeaders()),
                        MAX_TOTAL_WAIT_MILLIS - totalWaited);
                if (delay <= 0) {
                    throw e;
                }
                log.info("Gemini API returned HTTP {} on attempt {}, retrying in {} ms", status, attempt, delay);
                totalWaited += sleepOrRethrow(delay, e);
            } catch (ResourceAccessException e) {
                if (!isTimeout(e) || attempt > maxRetries) {
                    throw e;
                }
                long delay = Math.min(retryDelay(attempt, null), MAX_TOTAL_WAIT_MILLIS - totalWaited);
                if (delay <= 0) {
                    throw e;
                }
                log.info("Gemini API call timed out on attempt {} ({}), retrying in {} ms",
                        attempt, e.getClass().getSimpleName(), delay);
                totalWaited += sleepOrRethrow(delay, e);
            }
        }
    }

    long retryDelay(int attempt, HttpHeaders headers) {
        String retryAfter = headers != null ? headers.getFirst(HttpHeaders.RETRY_AFTER) : null;
        if (retryAfter != null) {
            try {
                long seconds = Long.parseLong(retryAfter.trim());
                return Math.min(Math.max(seconds, 0) * 1_000, MAX_RETRY_AFTER_MILLIS);
            } catch (NumberFormatException ignored) {
                // HTTP-date form: fall back to exponential backoff.
            }
        }
        long backoff = BASE_BACKOFF_MILLIS << (attempt - 1);
        return backoff + (long) (jitter.getAsDouble() * MAX_JITTER_MILLIS);
    }

    private long sleepOrRethrow(long delay, RuntimeException cause) {
        try {
            sleeper.sleep(delay);
            return delay;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw cause;
        }
    }

    private static boolean isTimeout(ResourceAccessException e) {
        for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException || t instanceof ConnectException
                    || t instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> buildRequestBody(byte[] image, String mediaType, List<String> knownCategories) {
        String base64Image = Base64.getEncoder().encodeToString(image);
        return Map.of(
                "contents", List.of(Map.of(
                        "role", "user",
                        "parts", List.of(
                                Map.of("inline_data", Map.of(
                                        "mime_type", mediaType,
                                        "data", base64Image)),
                                Map.of("text", ExtractionPayload.prompt(knownCategories))))),
                "generationConfig", Map.of(
                        "responseMimeType", "application/json",
                        "responseJsonSchema", RESPONSE_SCHEMA));
    }

    private ExtractionPayload parsePayload(GenerateContentResponse response) {
        if (response == null) {
            throw new IllegalStateException("Empty Gemini response");
        }
        if (response.promptFeedback() != null && response.promptFeedback().blockReason() != null) {
            throw new IllegalStateException("Prompt blocked by Gemini: " + response.promptFeedback().blockReason());
        }
        if (response.candidates() == null || response.candidates().isEmpty()) {
            throw new IllegalStateException("No candidates in Gemini response");
        }
        GenerateContentResponse.Candidate candidate = response.candidates().getFirst();
        if (!FINISH_REASON_STOP.equals(candidate.finishReason())) {
            throw new IllegalStateException("Gemini finished with reason " + candidate.finishReason());
        }
        // Skip thought-summary parts; the answer is the first plain text part.
        String text = candidate.content() == null || candidate.content().parts() == null ? null
                : candidate.content().parts().stream()
                        .filter(part -> part.text() != null && !Boolean.TRUE.equals(part.thought()))
                        .map(GenerateContentResponse.Part::text)
                        .findFirst()
                        .orElse(null);
        if (text == null) {
            throw new IllegalStateException("No text part in Gemini response");
        }
        try {
            return objectMapper.readValue(text, ExtractionPayload.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Malformed extraction payload from Gemini", e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GenerateContentResponse(List<Candidate> candidates, PromptFeedback promptFeedback) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Candidate(Content content, String finishReason) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Content(List<Part> parts) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Part(String text, Boolean thought) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record PromptFeedback(String blockReason) {
        }
    }
}
