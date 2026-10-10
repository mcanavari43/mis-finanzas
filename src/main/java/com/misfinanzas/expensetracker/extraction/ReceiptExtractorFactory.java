package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.domain.AiProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds a receipt extractor for one provider and one user's API key, per
 * request. The expensive and shared parts (the HTTP request factory with its
 * timeouts, the {@link ObjectMapper}, the model chains and retry policy) are
 * created once and reused; only the key is per call, and it never outlives the
 * extractor that carries it.
 *
 * <p>Base URLs come from application properties only, never from a user, so a
 * user cannot aim a request at an internal host (SSRF). The https-only rule
 * for the OpenAI-compatible URL is checked once at startup (and again by the
 * adapter).
 */
public class ReceiptExtractorFactory {

    private static final Logger log = LoggerFactory.getLogger(ReceiptExtractorFactory.class);

    private final RestClient.Builder openAiBuilder;
    private final RestClient.Builder geminiBuilder;
    private final ObjectMapper objectMapper;
    private final OpenAiCompatibleReceiptExtractor.Options openAiOptions;
    private final GeminiReceiptExtractor.Options geminiOptions;

    public ReceiptExtractorFactory(RestClient.Builder openAiBuilder, RestClient.Builder geminiBuilder,
                                   ObjectMapper objectMapper, OpenAiCompatibleReceiptExtractor.Options openAiOptions,
                                   GeminiReceiptExtractor.Options geminiOptions) {
        this.openAiBuilder = openAiBuilder;
        this.geminiBuilder = geminiBuilder;
        this.objectMapper = objectMapper;
        this.openAiOptions = openAiOptions;
        this.geminiOptions = geminiOptions;
        String baseUrl = OpenAiCompatibleReceiptExtractor.validatedBaseUrl(openAiOptions.baseUrl());
        log.info("OpenAI-compatible receipt extraction at {} with model chain {}", baseUrl,
                ModelFallbackExecutor.chain(openAiOptions.model(), openAiOptions.fallbackModels()));
        log.info("Gemini receipt extraction model chain: {}", geminiOptions.chain());
    }

    /**
     * @throws IllegalArgumentException when the key is blank
     */
    public ReceiptExtractor create(AiProvider provider, String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("An API key is required");
        }
        // The adapters configure the builder they are given, so each gets its own copy.
        return switch (provider) {
            case GEMINI -> new GeminiReceiptExtractor(geminiBuilder.clone(), objectMapper, apiKey, geminiOptions);
            case OPENROUTER -> new OpenAiCompatibleReceiptExtractor(openAiBuilder.clone(), objectMapper, apiKey,
                    openAiOptions);
        };
    }
}
