package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.Base64;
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
 * Vision adapter for any OpenAI-compatible Chat Completions API behind
 * {@link ReceiptExtractor}: {@code POST {baseUrl}/chat/completions} with a
 * text part (the shared {@link ExtractionPayload} prompt) and an
 * {@code image_url} part carrying a {@code data:<mime>;base64,...} URL.
 *
 * <p>The same code works for OpenRouter (default,
 * {@code https://openrouter.ai/api/v1}), Mistral
 * ({@code https://api.mistral.ai/v1}) or a local Ollama
 * ({@code http://localhost:11434/v1}): only {@code openrouter.base-url},
 * the key and the model IDs change. Because the key is sent as a Bearer
 * header on every request, the base URL must use https unless it points at
 * localhost.
 *
 * <p>JSON output is requested with {@code response_format: json_object};
 * providers that do not support it ignore it, and replies wrapped in
 * markdown fences are unwrapped before parsing. An error object inside a 200
 * reply is treated like the equivalent HTTP status; an empty, truncated or
 * non-JSON reply moves on to the next model.
 */
public class OpenAiCompatibleReceiptExtractor extends AbstractReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleReceiptExtractor.class);
    private static final Labels LABELS = new Labels("OpenAI-compatible", "OpenAI-compatible API",
            "OpenAI-compatible", "openrouter.api-key", "OPENROUTER_API_KEY");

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
    /** OpenRouter's optional app attribution header; other providers ignore it. */
    static final String APP_TITLE = "Mis Finanzas";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final Pattern FENCED_JSON = Pattern.compile("```(?:json)?\\s*(.*?)\\s*```", Pattern.DOTALL);

    /**
     * @param baseUrl API root without the {@code /chat/completions} suffix
     * @param model primary model ID
     * @param fallbackModels models tried in order when the previous one fails
     * @param policy retries, retry window and connect timeout
     */
    public record Options(String baseUrl, String model, List<String> fallbackModels, RetryPolicy policy) {

        public static Options defaults() {
            return new Options(DEFAULT_BASE_URL, DEFAULT_MODEL,
                    ModelFallbackExecutor.parseModelList(DEFAULT_FALLBACK_MODELS), RetryPolicy.defaults());
        }
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public OpenAiCompatibleReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper,
                                            String apiKey, Options options) {
        this(restClientBuilder, objectMapper, apiKey, options, Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble(), System::currentTimeMillis);
    }

    OpenAiCompatibleReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper,
                                     String apiKey, Options options, ModelFallbackExecutor.Sleeper sleeper,
                                     DoubleSupplier jitter, LongSupplier clockMillis) {
        super(log, LABELS, apiKey, ModelFallbackExecutor.chain(options.model(), options.fallbackModels()),
                options.policy(), sleeper, jitter, clockMillis);
        this.objectMapper = objectMapper;
        String baseUrl = validatedBaseUrl(options.baseUrl());
        if (apiKeyConfigured()) {
            log.info("OpenAI-compatible receipt extraction at {} with model chain {}", baseUrl, models());
        }
        RestClient.Builder builder = restClientBuilder.baseUrl(baseUrl).defaultHeader("X-Title", APP_TITLE);
        if (apiKeyConfigured()) {
            builder.defaultHeader("Authorization", "Bearer " + apiKey);
        }
        this.restClient = builder.build();
    }

    /**
     * Trims a trailing slash and rejects anything but https, except plain
     * http to a loopback host (e.g. Ollama), so the Bearer key is never sent
     * in clear text over the network.
     */
    static String validatedBaseUrl(String url) {
        String trimmed = url == null || url.isBlank() ? DEFAULT_BASE_URL : url.trim();
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("openrouter.base-url is not a valid URL", e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean secure = "https".equals(scheme) && !host.isEmpty();
        boolean loopback = "http".equals(scheme) && LOOPBACK_HOSTS.contains(host);
        if (!secure && !loopback) {
            throw new IllegalArgumentException("openrouter.base-url must use https (plain http is only allowed for "
                    + "localhost, 127.0.0.1 or ::1) because the API key is sent with every request");
        }
        return trimmed;
    }

    @Override
    ExtractionPayload extractWith(String model, byte[] image, String mediaType, List<String> knownCategories) {
        String dataUrl = "data:" + mediaType + ";base64," + Base64.getEncoder().encodeToString(image);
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
                                        Map.of("type", "text", "text", ExtractionPayload.prompt(knownCategories)),
                                        Map.of("type", "image_url", "image_url", Map.of("url", dataUrl)))))))
                .retrieve()
                .body(ChatCompletionResponse.class);
        return parsePayload(response);
    }

    private ExtractionPayload parsePayload(ChatCompletionResponse response) {
        // OpenRouter may answer 200 with an error object (e.g. an upstream 429,
        // 502 or a retired model): surface it as that HTTP status so the
        // fallback chain classifies it like a real HTTP error.
        if (response != null && response.error() != null) {
            int status = response.error().code() instanceof Number number ? number.intValue() : 502;
            if (status < 100 || status > 599) {
                status = 502;
            }
            throw new RestClientResponseException("Provider error", status, "", null, null, null);
        }
        if (response == null || response.choices() == null || response.choices().isEmpty()) {
            throw new ModelResponseException("No choices in OpenAI-compatible response");
        }
        ChatCompletionResponse.Choice choice = response.choices().getFirst();
        if (choice.finishReason() != null && !"stop".equalsIgnoreCase(choice.finishReason())) {
            throw new ModelResponseException("Model finished with reason " + choice.finishReason());
        }
        String content = choice.message() != null ? choice.message().content() : null;
        if (content == null || content.isBlank()) {
            throw new ModelResponseException("Empty message content in OpenAI-compatible response");
        }
        return readPayload(objectMapper, extractJson(content), "OpenAI-compatible model");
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
