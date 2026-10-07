package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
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
 * {@code ANTHROPIC_API_KEY} environment variable) and is optional: when it is
 * blank the app still starts, a warning is logged, and every extraction
 * returns {@link ExtractionResult#unreadable()} so the user gets the
 * manual-entry form.
 */
@Component
public class ClaudeReceiptExtractor implements ReceiptExtractor {

    private static final Logger log = LoggerFactory.getLogger(ClaudeReceiptExtractor.class);

    static final String MESSAGES_PATH = "/v1/messages";
    /** Overridable via {@code anthropic.model} / {@code ANTHROPIC_MODEL}. */
    static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    static final double READABLE_CONFIDENCE_THRESHOLD = 0.5;
    private static final String DEFAULT_CURRENCY = "EUR";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String model;
    private final boolean apiKeyConfigured;

    public ClaudeReceiptExtractor(RestClient.Builder restClientBuilder,
                                   ObjectMapper objectMapper,
                                   @Value("${anthropic.api-key:}") String apiKey,
                                   @Value("${anthropic.model:" + DEFAULT_MODEL + "}") String model) {
        this.objectMapper = objectMapper;
        this.model = model;
        this.apiKeyConfigured = apiKey != null && !apiKey.isBlank();
        if (!apiKeyConfigured) {
            log.warn("anthropic.api-key (ANTHROPIC_API_KEY) is not set: receipt extraction is disabled and "
                    + "every upload will fall back to manual entry");
        }
        this.restClient = restClientBuilder
                .baseUrl("https://api.anthropic.com")
                .defaultHeader("x-api-key", apiKey)
                .defaultHeader("anthropic-version", "2023-06-01")
                .build();
    }

    @Override
    public ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories) {
        if (!apiKeyConfigured) {
            log.warn("Receipt extraction skipped: no Anthropic API key configured (set ANTHROPIC_API_KEY)");
            return ExtractionResult.unreadable();
        }
        if (!ReceiptExtractor.isSupportedMediaType(mediaType)) {
            log.warn("Receipt extraction skipped: unsupported media type {}", mediaType);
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
                log.info("Receipt extraction confidence {} below threshold {}, falling back to manual entry",
                        confidence, READABLE_CONFIDENCE_THRESHOLD);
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
        } catch (RestClientResponseException e) {
            // Never propagate any failure; degrade to the same unreadable
            // fallback path (spec: "Extraction Failure Fallback" is never an
            // exception). Logs carry only status/exception summaries: never
            // the API key, the image bytes, or the response body.
            log.warn("Receipt extraction failed: Anthropic API returned HTTP {}", e.getStatusCode().value());
            return ExtractionResult.unreadable();
        } catch (RestClientException e) {
            log.warn("Receipt extraction failed: could not call Anthropic API ({}: {})",
                    e.getClass().getSimpleName(), e.getMessage());
            return ExtractionResult.unreadable();
        } catch (IllegalStateException | NumberFormatException | DateTimeParseException e) {
            log.warn("Receipt extraction failed: could not parse Claude response ({}: {})",
                    e.getClass().getSimpleName(), e.getMessage());
            return ExtractionResult.unreadable();
        } catch (RuntimeException e) {
            log.warn("Receipt extraction failed unexpectedly ({})", e.getClass().getSimpleName(), e);
            return ExtractionResult.unreadable();
        }
    }

    private Map<String, Object> buildRequestBody(byte[] image, String mediaType, List<String> knownCategories) {
        String base64Image = Base64.getEncoder().encodeToString(image);
        String prompt = buildPrompt(knownCategories);

        return Map.of(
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
        // Current models may return thinking blocks before the answer, so
        // read the first "text" block rather than the first block.
        String text = response == null || response.content() == null ? null : response.content().stream()
                .filter(block -> "text".equals(block.type()) && block.text() != null)
                .map(ClaudeMessageResponse.ContentBlock::text)
                .findFirst()
                .orElse(null);
        if (text == null) {
            throw new IllegalStateException("No text block in Claude response");
        }
        try {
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
