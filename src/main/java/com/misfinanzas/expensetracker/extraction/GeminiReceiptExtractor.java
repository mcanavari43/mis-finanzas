package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Google Gemini vision adapter behind {@link ReceiptExtractor}, calling the
 * {@code models/{model}:generateContent} REST endpoint.
 *
 * <p>The photo is sent as {@code inline_data} (base64 plus its real mime
 * type) and {@code generationConfig.responseMimeType=application/json} with a
 * JSON schema constrains the reply to the shared {@link ExtractionPayload}.
 * A reply without candidates, a blocked prompt, a finish reason other than
 * STOP or malformed JSON moves on to the next model of the chain; guards,
 * fallback and logging come from {@link AbstractReceiptExtractor}.
 *
 * <p>The API key ({@code gemini.api-key} / {@code GEMINI_API_KEY}) travels
 * only in the {@code x-goog-api-key} header, never in the URL, so it cannot
 * leak into access or error logs.
 */
public class GeminiReceiptExtractor extends AbstractReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(GeminiReceiptExtractor.class);
    private static final Labels LABELS = new Labels("Gemini", "Gemini API", "Gemini", "gemini.api-key",
            "GEMINI_API_KEY");

    public static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";
    static final String GENERATE_CONTENT_PATH = "/v1beta/models/{model}:generateContent";
    /** Stable, vision-capable Flash model with a free tier; {@code gemini.model}. */
    public static final String DEFAULT_MODEL = "gemini-3.8-flash";
    /** Other free-tier (no output charge) vision Flash models; {@code gemini.fallback-models}. */
    public static final String DEFAULT_FALLBACK_MODELS = "gemini-3.5-flash,gemini-3.7-flash";
    /**
     * Receipt extraction is mostly perception plus schema-constrained JSON, so
     * little reasoning is needed; LOW is also the lowest level gemini-3.8/3.7
     * Flash accept. Overridable via {@code gemini.thinking-level}.
     */
    public static final String DEFAULT_THINKING_LEVEL = "low";
    static final long FALLBACK_PAUSE_MILLIS = ModelFallbackExecutor.FALLBACK_PAUSE_MILLIS;
    private static final String FINISH_REASON_STOP = "STOP";

    private static final Pattern MODEL_VERSION = Pattern.compile("^gemini-(\\d+)(?:\\.(\\d+))?-.*");
    private static final Set<String> THINKING_LEVELS = Set.of("minimal", "low", "medium", "high");
    /**
     * Gemini 3+ models whose thinkingLevel does not accept MINIMAL (per the
     * thinking guide's supported-levels table); MINIMAL is raised to LOW.
     */
    private static final List<String> NO_MINIMAL_PREFIXES = List.of(
            "gemini-3.8-flash", "gemini-3.7-flash", "gemini-3-pro", "gemini-3.1-pro");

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
     * @param fallbackModels models tried in order when the previous one fails
     * @param policy retries, retry window and connect timeout
     * @param thinkingLevel minimal, low, medium or high; blank or "off" omits the thinking config
     */
    public record Options(String model, List<String> fallbackModels, RetryPolicy policy, String thinkingLevel) {

        public static Options defaults() {
            return new Options(DEFAULT_MODEL, parseModelList(DEFAULT_FALLBACK_MODELS), RetryPolicy.defaults(),
                    DEFAULT_THINKING_LEVEL);
        }

        /** Primary first, then fallbacks; blanks and duplicates removed. */
        List<String> chain() {
            return ModelFallbackExecutor.chain(model, fallbackModels);
        }
    }

    /** Splits a comma-separated model list, dropping blanks. */
    public static List<String> parseModelList(String commaSeparated) {
        return ModelFallbackExecutor.parseModelList(commaSeparated);
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String thinkingLevel;

    public GeminiReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper, String apiKey,
                                  Options options) {
        this(restClientBuilder, objectMapper, apiKey, options, Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble(), System::currentTimeMillis);
    }

    GeminiReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper, String apiKey,
                           Options options, ModelFallbackExecutor.Sleeper sleeper, DoubleSupplier jitter,
                           LongSupplier clockMillis) {
        super(log, LABELS, apiKey, options.chain(), options.policy(), sleeper, jitter, clockMillis);
        this.objectMapper = objectMapper;
        this.thinkingLevel = options.thinkingLevel();
        if (apiKeyConfigured()) {
            log.info("Gemini receipt extraction model chain: {}", models());
        }
        RestClient.Builder builder = restClientBuilder.baseUrl(DEFAULT_BASE_URL);
        if (apiKeyConfigured()) {
            builder.defaultHeader("x-goog-api-key", apiKey);
        }
        this.restClient = builder.build();
    }

    @Override
    ExtractionPayload extractWith(String model, byte[] image, String mediaType, List<String> knownCategories) {
        GenerateContentResponse response = restClient.post()
                .uri(GENERATE_CONTENT_PATH, model)
                .body(buildRequestBody(model, image, mediaType, knownCategories))
                .retrieve()
                .body(GenerateContentResponse.class);
        return parsePayload(response);
    }

    private Map<String, Object> buildRequestBody(String model, byte[] image, String mediaType,
                                                 List<String> knownCategories) {
        return Map.of(
                "contents", List.of(Map.of(
                        "role", "user",
                        "parts", List.of(
                                Map.of("inline_data", Map.of(
                                        "mime_type", mediaType,
                                        "data", Base64.getEncoder().encodeToString(image))),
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
            throw new ModelResponseException("Empty Gemini response");
        }
        if (response.promptFeedback() != null && response.promptFeedback().blockReason() != null) {
            throw new ModelResponseException("Prompt blocked by Gemini: " + response.promptFeedback().blockReason());
        }
        if (response.candidates() == null || response.candidates().isEmpty()) {
            throw new ModelResponseException("No candidates in Gemini response");
        }
        GenerateContentResponse.Candidate candidate = response.candidates().getFirst();
        if (!FINISH_REASON_STOP.equals(candidate.finishReason())) {
            throw new ModelResponseException("Gemini finished with reason " + candidate.finishReason());
        }
        // Skip thought-summary parts; the answer is the first plain text part.
        String text = candidate.content() == null || candidate.content().parts() == null ? null
                : candidate.content().parts().stream()
                        .filter(part -> part.text() != null && !Boolean.TRUE.equals(part.thought()))
                        .map(GenerateContentResponse.Part::text)
                        .findFirst()
                        .orElse(null);
        if (text == null) {
            throw new ModelResponseException("No text part in Gemini response");
        }
        return readPayload(objectMapper, text, "Gemini");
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
