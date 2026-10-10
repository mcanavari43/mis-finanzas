package com.misfinanzas.expensetracker.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.extraction.GeminiReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ManualOnlyReceiptExtractionService;
import com.misfinanzas.expensetracker.extraction.OpenAiCompatibleReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractorFactory;
import com.misfinanzas.expensetracker.extraction.RetryPolicy;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.service.UserKeyReceiptExtractionService;
import org.springframework.beans.factory.annotation.Value;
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
 * Wires receipt extraction. API keys are per user (stored encrypted, see
 * {@link UserKeyReceiptExtractionService}); only what is shared stays in
 * properties: base URLs, model chains, retries and timeouts. The {@code demo}
 * profile has no keys and no cipher, so it is manual entry only.
 */
@Configuration
public class ReceiptExtractionConfig {

    @Bean
    @Profile("demo")
    public ReceiptExtractionService demoReceiptExtractionService() {
        return new ManualOnlyReceiptExtractionService("demo profile");
    }

    @Bean
    @Profile("!demo")
    public ReceiptExtractorFactory receiptExtractorFactory(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${openrouter.base-url:" + OpenAiCompatibleReceiptExtractor.DEFAULT_BASE_URL + "}") String baseUrl,
            @Value("${openrouter.model:" + OpenAiCompatibleReceiptExtractor.DEFAULT_MODEL + "}") String openRouterModel,
            @Value("${openrouter.fallback-models:" + OpenAiCompatibleReceiptExtractor.DEFAULT_FALLBACK_MODELS + "}")
            String openRouterFallbacks,
            @Value("${openrouter.max-retries:" + RetryPolicy.DEFAULT_MAX_RETRIES + "}") int openRouterRetries,
            @Value("${openrouter.retry-window:25s}") String openRouterRetryWindow,
            @Value("${openrouter.connect-timeout:5s}") String openRouterConnectTimeout,
            @Value("${openrouter.read-timeout:20s}") String openRouterReadTimeout,
            @Value("${gemini.model:" + GeminiReceiptExtractor.DEFAULT_MODEL + "}") String geminiModel,
            @Value("${gemini.fallback-models:" + GeminiReceiptExtractor.DEFAULT_FALLBACK_MODELS + "}")
            String geminiFallbacks,
            @Value("${gemini.max-retries:" + RetryPolicy.DEFAULT_MAX_RETRIES + "}") int geminiRetries,
            @Value("${gemini.retry-window:25s}") String geminiRetryWindow,
            @Value("${gemini.thinking-level:" + GeminiReceiptExtractor.DEFAULT_THINKING_LEVEL + "}")
            String thinkingLevel,
            @Value("${gemini.connect-timeout:5s}") String geminiConnectTimeout,
            @Value("${gemini.read-timeout:20s}") String geminiReadTimeout) {
        Duration openRouterConnect = DurationStyle.detectAndParse(openRouterConnectTimeout);
        OpenAiCompatibleReceiptExtractor.Options openAiOptions = new OpenAiCompatibleReceiptExtractor.Options(baseUrl,
                openRouterModel, GeminiReceiptExtractor.parseModelList(openRouterFallbacks),
                new RetryPolicy(openRouterRetries, DurationStyle.detectAndParse(openRouterRetryWindow),
                        openRouterConnect));
        Duration geminiConnect = DurationStyle.detectAndParse(geminiConnectTimeout);
        GeminiReceiptExtractor.Options geminiOptions = new GeminiReceiptExtractor.Options(geminiModel,
                GeminiReceiptExtractor.parseModelList(geminiFallbacks),
                new RetryPolicy(geminiRetries, DurationStyle.detectAndParse(geminiRetryWindow), geminiConnect),
                thinkingLevel);
        // Each provider gets its own timeouts on a copy of the shared builder.
        RestClient.Builder openAiBuilder = restClientBuilder.clone().requestFactory(
                timeoutRequestFactory(openRouterConnect, DurationStyle.detectAndParse(openRouterReadTimeout)));
        RestClient.Builder geminiBuilder = restClientBuilder.clone().requestFactory(
                timeoutRequestFactory(geminiConnect, DurationStyle.detectAndParse(geminiReadTimeout)));
        return new ReceiptExtractorFactory(openAiBuilder, geminiBuilder, objectMapper, openAiOptions, geminiOptions);
    }

    @Bean
    @Profile("!demo")
    public ReceiptExtractionService userKeyReceiptExtractionService(UserAiSettingsRepository repository,
                                                                    SecretCipher cipher,
                                                                    ReceiptExtractorFactory factory,
                                                                    TransactionService transactionService) {
        return new UserKeyReceiptExtractionService(repository, cipher, factory, transactionService);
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
}
