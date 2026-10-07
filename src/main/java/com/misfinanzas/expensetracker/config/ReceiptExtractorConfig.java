package com.misfinanzas.expensetracker.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.extraction.ClaudeReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.GeminiReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Selects the single {@link ReceiptExtractor} adapter from
 * {@code receipt.extractor.provider} ({@code RECEIPT_EXTRACTOR_PROVIDER}):
 * {@code gemini} (default, also when the property is absent) or
 * {@code claude}. Both adapters tolerate a blank API key, so the app boots
 * with no keys at all and uploads fall back to manual entry.
 */
@Configuration
public class ReceiptExtractorConfig {

    static final String PROVIDER_PROPERTY = "receipt.extractor.provider";

    @Bean
    @ConditionalOnProperty(name = PROVIDER_PROPERTY, havingValue = "gemini", matchIfMissing = true)
    public ReceiptExtractor geminiReceiptExtractor(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${gemini.api-key:}") String apiKey,
            @Value("${gemini.model:" + GeminiReceiptExtractor.DEFAULT_MODEL + "}") String model,
            @Value("${gemini.fallback-models:" + GeminiReceiptExtractor.DEFAULT_FALLBACK_MODELS + "}")
            String fallbackModels,
            @Value("${gemini.max-retries:" + GeminiReceiptExtractor.DEFAULT_MAX_RETRIES + "}") int maxRetries,
            @Value("${gemini.retry-window:25s}") String retryWindow,
            @Value("${gemini.thinking-level:" + GeminiReceiptExtractor.DEFAULT_THINKING_LEVEL + "}")
            String thinkingLevel) {
        GeminiReceiptExtractor.Options options = new GeminiReceiptExtractor.Options(model,
                GeminiReceiptExtractor.parseModelList(fallbackModels), maxRetries,
                DurationStyle.detectAndParse(retryWindow), thinkingLevel);
        return new GeminiReceiptExtractor(restClientBuilder, objectMapper, apiKey, options);
    }

    @Bean
    @ConditionalOnProperty(name = PROVIDER_PROPERTY, havingValue = "claude")
    public ReceiptExtractor claudeReceiptExtractor(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${anthropic.api-key:}") String apiKey,
            @Value("${anthropic.model:" + ClaudeReceiptExtractor.DEFAULT_MODEL + "}") String model) {
        return new ClaudeReceiptExtractor(restClientBuilder, objectMapper, apiKey, model);
    }
}
