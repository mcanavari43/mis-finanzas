package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Vision adapter for any OpenAI-compatible Chat Completions API behind
 * {@link ReceiptExtractor}: {@code POST {baseUrl}/chat/completions} with a
 * text part (the shared {@link ExtractionPayload} prompt) and an
 * {@code image_url} part carrying a {@code data:<mime>;base64,...} URL.
 *
 * <p>The same code works for OpenRouter (default,
 * {@code https://openrouter.ai/api/v1}), Mistral
 * ({@code https://api.mistral.ai/v1}) or a local Ollama
 * ({@code http://localhost:11434/v1}): only {@code openrouter.base-url},
 * the key and the model IDs change.
 *
 * <p>JSON output is requested with {@code response_format: json_object};
 * providers that do not support it ignore it, and replies wrapped in
 * markdown fences are unwrapped before parsing. The key travels only in the
 * {@code Authorization: Bearer} header. Transient failures fall back across
 * the model chain via {@link ModelFallbackExecutor}. A blank key keeps the app
 * booting and every extraction returns {@link ExtractionResult#unreadable()}.
 */
public class OpenAiCompatibleReceiptExtractor implements ReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleReceiptExtractor.class);

    public static final String DEFAULT_BASE_URL = "https://openrouter.ai/api/v1";
    static final String CHAT_COMPLETIONS_PATH = "/chat/completions";
    /**
     * Free OpenRouter vision models (":free", zero prompt and completion
     * price, image input). Overridable via {@code openrouter.model} and
     * {@code openrouter.fallback-models}.
     */
    public static final String DEFAULT_MODEL = "google/gemma-4-31b-it:free";
    public static final String DEFAULT_FALLBACK_MODELS =
            "thinkingmachines/inkling:free,google/gemma-4-26b-a4b-it:free";
    public static final int DEFAULT_MAX_RETRIES = 1;
    public static final Duration DEFAULT_RETRY_WINDOW = Duration.ofSeconds(25);
    /** OpenRouter's optional app attribution header; other providers ignore it. */
    static final String APP_TITLE = "Mis Finanzas";
    static final double READABLE_CONFIDENCE_THRESHOLD = ExtractionPayload.READABLE_CONFIDENCE_THRESHOLD;
    private static final Pattern FENCED_JSON = Pattern.compile("```(?:json)?\\s*(.*?)\\s*```", Pattern.DOTALL);

    /**
     * @param baseUrl API root without the {@code /chat/completions} suffix
     * @param model primary model ID
     * @param fallbackModels models tried in order after a transient failure
     * @param maxRetries extra passes over the whole chain once every model failed
     * @param retryWindow no new attempt starts once this much time has elapsed
     */
    public record Options(String baseUrl, String model, List<String> fallbackModels, int maxRetries,
                          Duration retryWindow) {

        public static Options defaults() {
            return new Options(DEFAULT_BASE_URL, DEFAULT_MODEL,
                    ModelFallbackExecutor.parseModelList(DEFAULT_FALLBACK_MODELS), DEFAULT_MAX_RETRIES,
                    DEFAULT_RETRY_WINDOW);
        }
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ModelFallbackExecutor fallback;
    private final boolean apiKeyConfigured;

    public OpenAiCompatibleReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper,
                                            String apiKey, Options options) {
        this(restClientBuilder, objectMapper, apiKey, options, Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble(), System::currentTimeMillis);
    }

    OpenAiCompatibleReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper,
                                     String apiKey, Options options, ModelFallbackExecutor.Sleeper sleeper,
                                     DoubleSupplier jitter, LongSupplier clockMillis) {
        this.objectMapper = objectMapper;
        this.fallback = new ModelFallbackExecutor("OpenAI-compatible", log,
                ModelFallbackExecutor.chain(options.model(), options.fallbackModels()), options.maxRetries(),
                options.retryWindow(), sleeper, jitter, clockMillis);
        this.apiKeyConfigured = apiKey != null && !apiKey.isBlank();
        String baseUrl = stripTrailingSlash(options.baseUrl());
        if (!apiKeyConfigured) {
            log.warn("openrouter.api-key (OPENROUTER_API_KEY) is not set: receipt extraction is disabled and "
                    + "every upload will fall back to manual entry");
        } else {
            log.info("OpenAI-compatible receipt extraction at {} with model chain {}", baseUrl, fallback.models());
        }
        RestClient.Builder builder = restClientBuilder.baseUrl(baseUrl).defaultHeader("X-Title", APP_TITLE);
        if (apiKeyConfigured) {
            builder.defaultHeader("Authorization", "Bearer " + apiKey);
        }
        this.restClient = builder.build();
    }

    @Override
    public ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories) {
        if (!apiKeyConfigured) {
            log.warn("Receipt extraction skipped: no OpenAI-compatible API key configured (set OPENROUTER_API_KEY)");
            return ExtractionResult.unreadable();
        }
        if (!ReceiptExtractor.isSupportedMediaType(mediaType)) {
            log.warn("Receipt extraction skipped: unsupported media type {}", mediaType);
            return ExtractionResult.unreadable();
        }
        String dataUrl = "data:" + ReceiptExtractor.normalizeMediaType(mediaType) + ";base64,"
                + Base64.getEncoder().encodeToString(image);
        String prompt = ExtractionPayload.prompt(knownCategories);
        try {
            ChatCompletionResponse response = fallback.execute(model -> call(model, prompt, dataUrl));
            ExtractionPayload payload = parsePayload(response);
            if (!payload.isReadable()) {
                log.info("Receipt extraction confidence {} below threshold {}, falling back to manual entry",
                        payload.confidenceOrZero(), READABLE_CONFIDENCE_THRESHOLD);
                return ExtractionResult.unreadable();
            }
            return payload.toReadableResult();
        } catch (RestClientResponseException e) {
            // Status only: never the key, the image bytes, or the response body.
            log.warn("Receipt extraction failed: OpenAI-compatible API returned HTTP {}", e.getStatusCode().value());
            return ExtractionResult.unreadable();
        } catch (RestClientException e) {
            log.warn("Receipt extraction failed: could not call OpenAI-compatible API ({}: {})",
                    e.getClass().getSimpleName(), e.getMessage());
            return ExtractionResult.unreadable();
        } catch (IllegalStateException | NumberFormatException | DateTimeParseException e) {
            log.warn("Receipt extraction failed: could not parse OpenAI-compatible response ({}: {})",
                    e.getClass().getSimpleName(), e.getMessage());
            return ExtractionResult.unreadable();
        } catch (RuntimeException e) {
            log.warn("Receipt extraction failed unexpectedly ({})", e.getClass().getSimpleName(), e);
            return ExtractionResult.unreadable();
        }
    }

    private ChatCompletionResponse call(String model, String prompt, String dataUrl) {
        ChatCompletionResponse response = restClient.post()
                .uri(CHAT_COMPLETIONS_PATH)
                .body(Map.of(
                        "model", model,
                        "temperature", 0,
                        "response_format", Map.of("type", "json_object"),
                        "messages", List.of(Map.of(
                                "role", "user",
                                // Text first, then the image, as OpenRouter recommends.
                                "content", List.of(
                                        Map.of("type", "text", "text", prompt),
                                        Map.of("type", "image_url", "image_url", Map.of("url", dataUrl)))))))
                .retrieve()
                .body(ChatCompletionResponse.class);
        // OpenRouter may answer 200 with an error object (e.g. an upstream 429
        // or 502): surface it as an HTTP error so the fallback chain applies.
        if (response != null && response.error() != null) {
            int status = response.error().code() instanceof Number number ? number.intValue() : 502;
            if (status < 100 || status > 599) {
                status = 502;
            }
            throw new RestClientResponseException("Provider error", status, "", null, null, null);
        }
        return response;
    }

    private ExtractionPayload parsePayload(ChatCompletionResponse response) {
        if (response == null || response.choices() == null || response.choices().isEmpty()) {
            throw new IllegalStateException("No choices in OpenAI-compatible response");
        }
        ChatCompletionResponse.Choice choice = response.choices().getFirst();
        if (choice.finishReason() != null && !"stop".equalsIgnoreCase(choice.finishReason())) {
            throw new IllegalStateException("Model finished with reason " + choice.finishReason());
        }
        String content = choice.message() != null ? choice.message().content() : null;
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("Empty message content in OpenAI-compatible response");
        }
        try {
            return objectMapper.readValue(extractJson(content), ExtractionPayload.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Malformed extraction payload from OpenAI-compatible model", e);
        }
    }

    /**
     * Unwraps replies such as {@code ```json {...} ```} or prose around a
     * JSON object, which many open models produce even in JSON mode.
     */
    static String extractJson(String content) {
        String text = content.trim();
        Matcher fenced = FENCED_JSON.matcher(text);
        if (fenced.find()) {
            text = fenced.group(1).trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return start >= 0 && end > start ? text.substring(start, end + 1) : text;
    }

    private static String stripTrailingSlash(String url) {
        String trimmed = url == null || url.isBlank() ? DEFAULT_BASE_URL : url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ChatCompletionResponse(List<Choice> choices, ProviderError error) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Choice(Message message, @JsonProperty("finish_reason") String finishReason) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Message(String content) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record ProviderError(Object code, String message) {
        }
    }
}
