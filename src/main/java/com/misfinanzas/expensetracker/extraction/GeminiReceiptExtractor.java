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
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * Google Gemini vision adapter behind {@link ReceiptExtractor}, calling the
 * {@code models/{model}:generateContent} REST endpoint.
 *
 * <p>The photo is sent as {@code inline_data} (base64 plus its real mime
 * type) and {@code generationConfig.responseMimeType=application/json} with a
 * JSON schema constrains the reply to the same payload the Claude adapter
 * asks for (see {@link ExtractionPayload}).
 *
 * <p>Free-tier models are often overloaded, so a transient failure (HTTP
 * 429/500/503/504 or a timeout) moves straight to the next model of the
 * fallback chain after a short pause instead of hammering the same model.
 * Once every model failed, the whole chain is retried at most
 * {@code maxRetries} times after a backoff, and no new attempt starts once
 * the retry window has elapsed, which bounds the total upload time.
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

    public static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";
    static final String GENERATE_CONTENT_PATH = "/v1beta/models/{model}:generateContent";
    /**
     * Stable, vision-capable Flash model with a free tier. Overridable via
     * {@code gemini.model} / {@code GEMINI_MODEL}.
     */
    public static final String DEFAULT_MODEL = "gemini-3.8-flash";
    /**
     * Other stable, vision-capable Flash models whose free tier charges
     * neither input nor output. Overridable via {@code gemini.fallback-models}.
     */
    public static final String DEFAULT_FALLBACK_MODELS = "gemini-3.5-flash,gemini-3.7-flash";
    /** Whole-chain retries after every model failed; {@code gemini.max-retries}. */
    public static final int DEFAULT_MAX_RETRIES = 1;
    /** No new attempt starts after this long; {@code gemini.retry-window}. */
    public static final Duration DEFAULT_RETRY_WINDOW = Duration.ofSeconds(25);
    /**
     * Receipt extraction is mostly perception plus schema-constrained JSON, so
     * little reasoning is needed; LOW is also the lowest level gemini-3.8/3.7
     * Flash accept. Overridable via {@code gemini.thinking-level}.
     */
    public static final String DEFAULT_THINKING_LEVEL = "low";
    static final double READABLE_CONFIDENCE_THRESHOLD = ExtractionPayload.READABLE_CONFIDENCE_THRESHOLD;
    private static final String FINISH_REASON_STOP = "STOP";

    private static final Pattern MODEL_VERSION = Pattern.compile("^gemini-(\\d+)(?:\\.(\\d+))?-.*");
    private static final Set<String> THINKING_LEVELS = Set.of("minimal", "low", "medium", "high");
    /**
     * Gemini 3+ models whose thinkingLevel does not accept MINIMAL (per the
     * thinking guide's supported-levels table); MINIMAL is raised to LOW.
     */
    private static final List<String> NO_MINIMAL_PREFIXES = List.of(
            "gemini-3.8-flash", "gemini-3.7-flash", "gemini-3-pro", "gemini-3.1-pro");

    static final long FALLBACK_PAUSE_MILLIS = 300;
    static final long BASE_BACKOFF_MILLIS = 1_000;
    static final long MAX_JITTER_MILLIS = 250;
    static final long MAX_RETRY_AFTER_MILLIS = 5_000;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 500, 503, 504);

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

    /**
     * Tunables bound from {@code gemini.*} properties.
     *
     * @param model primary model ID
     * @param fallbackModels models tried in order after the primary fails transiently
     * @param maxRetries extra passes over the whole chain once every model failed
     * @param retryWindow no new attempt starts once this much time has elapsed
     * @param thinkingLevel minimal, low, medium or high; blank or "off" omits the thinking config
     */
    public record Options(String model, List<String> fallbackModels, int maxRetries, Duration retryWindow,
                          String thinkingLevel) {

        public static Options defaults() {
            return new Options(DEFAULT_MODEL, parseModelList(DEFAULT_FALLBACK_MODELS), DEFAULT_MAX_RETRIES,
                    DEFAULT_RETRY_WINDOW, DEFAULT_THINKING_LEVEL);
        }

        /** Primary first, then fallbacks; blanks and duplicates removed. */
        List<String> chain() {
            Set<String> ordered = new LinkedHashSet<>();
            ordered.add(model.trim());
            if (fallbackModels != null) {
                fallbackModels.stream().map(String::trim).filter(m -> !m.isEmpty()).forEach(ordered::add);
            }
            return List.copyOf(ordered);
        }
    }

    /** Splits a comma-separated model list, dropping blanks. */
    public static List<String> parseModelList(String commaSeparated) {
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

    /** Blocks the calling thread; injectable so tests never actually sleep. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final List<String> models;
    private final int maxRetries;
    private final long retryWindowMillis;
    private final String thinkingLevel;
    private final boolean apiKeyConfigured;
    private final Sleeper sleeper;
    private final DoubleSupplier jitter;
    private final LongSupplier clockMillis;

    public GeminiReceiptExtractor(RestClient.Builder restClientBuilder,
                                  ObjectMapper objectMapper,
                                  String apiKey,
                                  Options options) {
        this(restClientBuilder, objectMapper, apiKey, options, Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble(), System::currentTimeMillis);
    }

    GeminiReceiptExtractor(RestClient.Builder restClientBuilder,
                           ObjectMapper objectMapper,
                           String apiKey,
                           Options options,
                           Sleeper sleeper,
                           DoubleSupplier jitter,
                           LongSupplier clockMillis) {
        this.objectMapper = objectMapper;
        this.models = options.chain();
        this.maxRetries = Math.max(0, options.maxRetries());
        this.retryWindowMillis = options.retryWindow().toMillis();
        this.thinkingLevel = options.thinkingLevel();
        this.sleeper = sleeper;
        this.jitter = jitter;
        this.clockMillis = clockMillis;
        this.apiKeyConfigured = apiKey != null && !apiKey.isBlank();
        if (!apiKeyConfigured) {
            log.warn("gemini.api-key (GEMINI_API_KEY) is not set: receipt extraction is disabled and "
                    + "every upload will fall back to manual entry");
        } else {
            log.info("Gemini receipt extraction model chain: {}", models);
        }
        RestClient.Builder builder = restClientBuilder.baseUrl(DEFAULT_BASE_URL);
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
            GenerateContentResponse response = callWithFallback(image,
                    ReceiptExtractor.normalizeMediaType(mediaType), knownCategories);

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
     * Walks the model chain: a transient failure (HTTP 429/500/503/504 or a
     * connect/read timeout) moves to the next model after
     * {@link #FALLBACK_PAUSE_MILLIS}; when the whole chain failed it is
     * retried up to {@code maxRetries} times after a backoff (or the capped
     * Retry-After). No attempt starts after the retry window. Any other error,
     * or the last transient one when nothing is left to try, propagates.
     */
    private GenerateContentResponse callWithFallback(byte[] image, String mediaType, List<String> knownCategories) {
        long start = clockMillis.getAsLong();
        int attempt = 0;
        for (int pass = 0; ; pass++) {
            for (int index = 0; index < models.size(); index++) {
                String current = models.get(index);
                attempt++;
                RuntimeException failure;
                HttpHeaders failureHeaders = null;
                try {
                    GenerateContentResponse response = restClient.post()
                            .uri(GENERATE_CONTENT_PATH, current)
                            .body(buildRequestBody(current, image, mediaType, knownCategories))
                            .retrieve()
                            .body(GenerateContentResponse.class);
                    log.info("Gemini model {} answered on attempt {}", current, attempt);
                    return response;
                } catch (RestClientResponseException e) {
                    int status = e.getStatusCode().value();
                    if (!RETRYABLE_STATUSES.contains(status)) {
                        throw e;
                    }
                    log.info("Gemini model {} failed on attempt {} with HTTP {}", current, attempt, status);
                    failure = e;
                    failureHeaders = e.getResponseHeaders();
                } catch (ResourceAccessException e) {
                    if (!isTimeout(e)) {
                        throw e;
                    }
                    log.info("Gemini model {} timed out on attempt {}", current, attempt);
                    failure = e;
                }

                boolean nextModel = index < models.size() - 1;
                if (!nextModel && pass >= maxRetries) {
                    throw failure;
                }
                long remaining = retryWindowMillis - (clockMillis.getAsLong() - start);
                if (remaining <= 0) {
                    log.info("Gemini retry window of {} ms exhausted after {} attempts", retryWindowMillis, attempt);
                    throw failure;
                }
                long delay = Math.min(nextModel ? FALLBACK_PAUSE_MILLIS : retryDelay(pass + 1, failureHeaders),
                        remaining);
                if (nextModel) {
                    log.info("Falling back to Gemini model {} in {} ms", models.get(index + 1), delay);
                } else {
                    log.info("Every Gemini model failed, retrying the chain in {} ms", delay);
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

    private static boolean isTimeout(ResourceAccessException e) {
        for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException || t instanceof ConnectException
                    || t instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> buildRequestBody(String model, byte[] image, String mediaType,
                                                 List<String> knownCategories) {
        String base64Image = Base64.getEncoder().encodeToString(image);
        return Map.of(
                "contents", List.of(Map.of(
                        "role", "user",
                        "parts", List.of(
                                Map.of("inline_data", Map.of(
                                        "mime_type", mediaType,
                                        "data", base64Image)),
                                Map.of("text", ExtractionPayload.prompt(knownCategories))))),
                "generationConfig", generationConfig(model));
    }

    /**
     * The thinking control each model family accepts: Gemini 3+ takes
     * {@code thinkingLevel} (sending it to earlier models is an error), Gemini
     * 2.x takes an integer {@code thinkingBudget}. Unknown families, or a
     * blank/"off"/unknown level, get no thinking config (model default).
     */
    static Map<String, Object> thinkingConfig(String model, String level) {
        String normalized = level == null ? "" : level.trim().toLowerCase(Locale.ROOT);
        if (!THINKING_LEVELS.contains(normalized)) {
            return null;
        }
        Matcher version = MODEL_VERSION.matcher(model);
        if (!version.matches()) {
            return null;
        }
        int major = Integer.parseInt(version.group(1));
        if (major >= 3) {
            if ("minimal".equals(normalized) && NO_MINIMAL_PREFIXES.stream().anyMatch(model::startsWith)) {
                normalized = "low";
            }
            return Map.of("thinkingLevel", normalized.toUpperCase(Locale.ROOT));
        }
        if (major == 2) {
            boolean pro = model.contains("-pro");
            int budget = switch (normalized) {
                // Pro cannot turn thinking off; its smallest budget is 128.
                case "minimal" -> pro ? 128 : 0;
                case "low" -> 1024;
                case "medium" -> 8192;
                default -> 24576;
            };
            return Map.of("thinkingBudget", budget);
        }
        return null;
    }

    private Map<String, Object> generationConfig(String model) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("responseMimeType", "application/json");
        config.put("responseJsonSchema", RESPONSE_SCHEMA);
        Map<String, Object> thinking = thinkingConfig(model, thinkingLevel);
        if (thinking != null) {
            config.put("thinkingConfig", thinking);
        }
        return config;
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
