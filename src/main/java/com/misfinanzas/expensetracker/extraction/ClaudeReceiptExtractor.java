package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Anthropic Claude vision adapter behind {@link ReceiptExtractor}.
 *
 * <p>Sends the receipt photo and a prompt asking Claude to reply with a JSON
 * payload (merchant, total, date, category, currency, confidence).
 *
 * <p>The API key is read from {@code anthropic.api-key} (bound to the
 * {@code ANTHROPIC_API_KEY} environment variable) with no baked-in default —
 * it must be supplied by the environment.
 */
@Component
public class ClaudeReceiptExtractor implements ReceiptExtractor {

    static final String MESSAGES_PATH = "/v1/messages";
    static final double READABLE_CONFIDENCE_THRESHOLD = 0.5;
    private static final String DEFAULT_CURRENCY = "EUR";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String model;

    public ClaudeReceiptExtractor(RestClient.Builder restClientBuilder,
                                   ObjectMapper objectMapper,
                                   @Value("${anthropic.api-key}") String apiKey,
                                   @Value("${anthropic.model:claude-3-5-sonnet-20241022}") String model) {
        this.objectMapper = objectMapper;
        this.model = model;
        this.restClient = restClientBuilder
                .baseUrl("https://api.anthropic.com")
                .defaultHeader("x-api-key", apiKey)
                .defaultHeader("anthropic-version", "2023-06-01")
                .build();
    }

    @Override
    public ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories) {
        if (!ReceiptExtractor.isSupportedMediaType(mediaType)) {
            return ExtractionResult.unreadable();
        }
        try {
            ClaudeMessageResponse response = restClient.post()
                    .uri(MESSAGES_PATH)
                    .body(buildRequestBody(image, ReceiptExtractor.normalizeMediaType(mediaType), knownCategories))
                    .retrieve()
                    .body(ClaudeMessageResponse.class);

            ExtractionPayload payload = parsePayload(response);
            double confidence = payload.confidence() != null ? payload.confidence() : 0.0;

            if (confidence < READABLE_CONFIDENCE_THRESHOLD) {
                return ExtractionResult.unreadable();
            }

            return new ExtractionResult(
                    payload.merchant(),
                    parseTotal(payload.total()),
                    parseDate(payload.date()),
                    payload.category(),
                    payload.currency() != null ? payload.currency() : DEFAULT_CURRENCY,
                    confidence,
                    true);
        } catch (Exception e) {
            // Network error, non-2xx response, malformed JSON, unparsable
            // total/date, etc. — never propagate; degrade to the same
            // unreadable/low-confidence fallback path (spec: "Extraction
            // Failure Fallback" is never an exception).
            return ExtractionResult.unreadable();
        }
    }

    private Map<String, Object> buildRequestBody(byte[] image, String mediaType, List<String> knownCategories) {
        String base64Image = Base64.getEncoder().encodeToString(image);
        String prompt = buildPrompt(knownCategories);

        return Map.of(
                "model", model,
                "max_tokens", 1024,
                "messages", List.of(Map.of(
                        "role", "user",
                        "content", List.of(
                                Map.of("type", "image", "source", Map.of(
                                        "type", "base64",
                                        "media_type", mediaType,
                                        "data", base64Image)),
                                Map.of("type", "text", "text", prompt)))));
    }

    private String buildPrompt(List<String> knownCategories) {
        return "You are extracting structured data from a receipt photo. Reply with ONLY a JSON "
                + "object (no prose, no markdown fences) with exactly these fields: "
                + "\"merchant\" (string), \"total\" (decimal string), \"date\" (ISO yyyy-MM-dd string), "
                + "\"category\" (string - prefer reusing one of the known categories below when it fits), "
                + "\"currency\" (ISO 4217 code, default \"EUR\" if not visible), "
                + "\"confidence\" (number 0.0-1.0, how confident you are the photo was readable). "
                + "Known categories: " + knownCategories;
    }

    private ExtractionPayload parsePayload(ClaudeMessageResponse response) {
        try {
            String text = response.content().get(0).text();
            return objectMapper.readValue(text, ExtractionPayload.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Malformed extraction payload from Claude", e);
        }
    }

    private BigDecimal parseTotal(String total) {
        return total != null ? new BigDecimal(total) : null;
    }

    private LocalDate parseDate(String date) {
        return date != null ? LocalDate.parse(date) : null;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ClaudeMessageResponse(List<ContentBlock> content) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record ContentBlock(String type, String text) {
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ExtractionPayload(
            String merchant,
            String total,
            String date,
            String category,
            String currency,
            Double confidence) {
    }
}
