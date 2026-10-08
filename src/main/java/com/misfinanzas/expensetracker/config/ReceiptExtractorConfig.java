package com.misfinanzas.expensetracker.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.extraction.ClaudeReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.DisabledReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.GeminiReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.OpenAiCompatibleReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.RetryPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Selects the single {@link ReceiptExtractor} adapter from
 * {@code receipt.extractor.provider} ({@code RECEIPT_EXTRACTOR_PROVIDER}):
 * {@code openrouter} (default, also when the property is absent; any
 * OpenAI-compatible API), {@code gemini}, {@code claude} or {@code disabled}.
 * The {@code demo} profile always uses the disabled extractor. Every adapter
 * tolerates a blank API key, so the app boots
 * with no keys at all and uploads fall back to manual entry.
 */
@Configuration
public class ReceiptExtractorConfig {

    static final String PROVIDER_PROPERTY = "receipt.extractor.provider";

    /** The public demo never reads receipts, whatever keys or provider the environment sets. */
    @Bean
    @Profile("demo")
    public ReceiptExtractor demoReceiptExtractor() {
        return new DisabledReceiptExtractor("demo profile");
    }

    @Bean
    @Profile("!demo")
    @ConditionalOnProperty(name = PROVIDER_PROPERTY, havingValue = "disabled")
    public ReceiptExtractor disabledReceiptExtractor() {
        return new DisabledReceiptExtractor(PROVIDER_PROPERTY + "=disabled");
    }

    @Bean
    @Profile("!demo")
    @ConditionalOnProperty(name = PROVIDER_PROPERTY, havingValue = "openrouter", matchIfMissing = true)
    public ReceiptExtractor openAiCompatibleReceiptExtractor(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${openrouter.base-url:" + OpenAiCompatibleReceiptExtractor.DEFAULT_BASE_URL + "}") String baseUrl,
            @Value("${openrouter.api-key:}") String apiKey,
            @Value("${openrouter.model:" + OpenAiCompatibleReceiptExtractor.DEFAULT_MODEL + "}") String model,
            @Value("${openrouter.fallback-models:" + OpenAiCompatibleReceiptExtractor.DEFAULT_FALLBACK_MODELS + "}")
            String fallbackModels,
            @Value("${openrouter.max-retries:" + RetryPolicy.DEFAULT_MAX_RETRIES + "}")
            int maxRetries,
            @Value("${openrouter.retry-window:25s}") String retryWindow,
            @Value("${openrouter.connect-timeout:5s}") String connectTimeout,
            @Value("${openrouter.read-timeout:20s}") String readTimeout) {
        Duration connect = DurationStyle.detectAndParse(connectTimeout);
        OpenAiCompatibleReceiptExtractor.Options options = new OpenAiCompatibleReceiptExtractor.Options(baseUrl,
                model, GeminiReceiptExtractor.parseModelList(fallbackModels),
                new RetryPolicy(maxRetries, DurationStyle.detectAndParse(retryWindow), connect));
        RestClient.Builder builder = restClientBuilder.clone().requestFactory(
                timeoutRequestFactory(connect, DurationStyle.detectAndParse(readTimeout)));
        return new OpenAiCompatibleReceiptExtractor(builder, objectMapper, apiKey, options);
    }

    @Bean
    @Profile("!demo")
    @ConditionalOnProperty(name = PROVIDER_PROPERTY, havingValue = "gemini")
    public ReceiptExtractor geminiReceiptExtractor(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${gemini.api-key:}") String apiKey,
            @Value("${gemini.model:" + GeminiReceiptExtractor.DEFAULT_MODEL + "}") String model,
            @Value("${gemini.fallback-models:" + GeminiReceiptExtractor.DEFAULT_FALLBACK_MODELS + "}")
            String fallbackModels,
            @Value("${gemini.max-retries:" + RetryPolicy.DEFAULT_MAX_RETRIES + "}") int maxRetries,
            @Value("${gemini.retry-window:25s}") String retryWindow,
            @Value("${gemini.thinking-level:" + GeminiReceiptExtractor.DEFAULT_THINKING_LEVEL + "}")
            String thinkingLevel,
            @Value("${gemini.connect-timeout:5s}") String connectTimeout,
            @Value("${gemini.read-timeout:20s}") String readTimeout) {
        Duration connect = DurationStyle.detectAndParse(connectTimeout);
        GeminiReceiptExtractor.Options options = new GeminiReceiptExtractor.Options(model,
                GeminiReceiptExtractor.parseModelList(fallbackModels),
                new RetryPolicy(maxRetries, DurationStyle.detectAndParse(retryWindow), connect), thinkingLevel);
        // Own timeouts on a copy of the builder: the shared spring.http.client
        // settings stay the default for the Claude client.
        RestClient.Builder geminiBuilder = restClientBuilder.clone().requestFactory(
                timeoutRequestFactory(connect, DurationStyle.detectAndParse(readTimeout)));
        return new GeminiReceiptExtractor(geminiBuilder, objectMapper, apiKey, options);
    }

    /**
     * Request factory with adapter-specific timeouts. A shorter read timeout
     * makes an overloaded model fail fast so the fallback chain can move on.
     *
     * <p>Uses the HttpURLConnection-based factory on purpose: its read timeout
     * always surfaces as a {@code SocketTimeoutException} (wrapped in
     * {@code ResourceAccessException}), which the fallback chain treats as
     * retryable. The JDK HttpClient factory cancels the exchange instead, and
     * on Linux that escapes as a raw {@code CancellationException}.
     */
    static ClientHttpRequestFactory timeoutRequestFactory(Duration connectTimeout, Duration readTimeout) {
        return ClientHttpRequestFactoryBuilder.simple().build(ClientHttpRequestFactorySettings.defaults()
                .withConnectTimeout(connectTimeout)
                .withReadTimeout(readTimeout));
    }

    @Bean
    @Profile("!demo")
    @ConditionalOnProperty(name = PROVIDER_PROPERTY, havingValue = "claude")
    public ReceiptExtractor claudeReceiptExtractor(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${anthropic.api-key:}") String apiKey,
            @Value("${anthropic.model:" + ClaudeReceiptExtractor.DEFAULT_MODEL + "}") String model) {
        return new ClaudeReceiptExtractor(restClientBuilder, objectMapper, apiKey, model);
    }
}
