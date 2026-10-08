package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Anthropic Claude vision adapter behind {@link ReceiptExtractor}.
 *
 * <p>Sends the receipt photo and a prompt asking Claude to reply with a JSON
 * payload (merchant, total, date, category, currency, confidence). A single
 * model and a single attempt; guards, logging and the confidence check come
 * from {@link AbstractReceiptExtractor}.
 *
 * <p>The API key ({@code anthropic.api-key} / {@code ANTHROPIC_API_KEY}) is
 * optional: when it is blank the app still starts, a warning is logged, and
 * every extraction returns {@link ExtractionResult#unreadable()}.
 *
 * <p>Registered by {@code ReceiptExtractorConfig} when
 * {@code receipt.extractor.provider=claude}.
 */
public class ClaudeReceiptExtractor extends AbstractReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(ClaudeReceiptExtractor.class);
    private static final Labels LABELS = new Labels("Anthropic", "Anthropic API", "Claude", "anthropic.api-key",
            "ANTHROPIC_API_KEY");

    static final String MESSAGES_PATH = "/v1/messages";
    /** Overridable via {@code anthropic.model} / {@code ANTHROPIC_MODEL}. */
    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public ClaudeReceiptExtractor(RestClient.Builder restClientBuilder, ObjectMapper objectMapper, String apiKey,
                                  String model) {
        super(log, LABELS, apiKey, List.of(model), RetryPolicy.singleAttempt(), Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble(), System::currentTimeMillis);
        this.objectMapper = objectMapper;
        this.restClient = restClientBuilder
                .baseUrl("https://api.anthropic.com")
                .defaultHeader("x-api-key", apiKey)
                .defaultHeader("anthropic-version", "2023-06-01")
                .build();
    }

    @Override
    ExtractionPayload extractWith(String model, byte[] image, String mediaType, List<String> knownCategories) {
        ClaudeMessageResponse response = restClient.post()
                .uri(MESSAGES_PATH)
                .body(Map.of(
                        "model", model,
                        // Headroom for the model's default adaptive thinking, which counts
                        // against max_tokens on current models.
                        "max_tokens", 4096,
                        "messages", List.of(Map.of(
                                "role", "user",
                                "content", List.of(
                                        Map.of("type", "image", "source", Map.of(
                                                "type", "base64",
                                                "media_type", mediaType,
                                                "data", Base64.getEncoder().encodeToString(image))),
                                        Map.of("type", "text", "text", ExtractionPayload.prompt(knownCategories)))))))
                .retrieve()
                .body(ClaudeMessageResponse.class);
        // Current models may return thinking blocks before the answer, so
        // read the first "text" block rather than the first block.
        String text = response == null || response.content() == null ? null : response.content().stream()
                .filter(block -> "text".equals(block.type()) && block.text() != null)
                .map(ClaudeMessageResponse.ContentBlock::text)
                .findFirst()
                .orElse(null);
        if (text == null) {
            throw new ModelResponseException("No text block in Claude response");
        }
        return readPayload(objectMapper, text, "Claude");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ClaudeMessageResponse(List<ContentBlock> content) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record ContentBlock(String type, String text) {
        }
    }
}
