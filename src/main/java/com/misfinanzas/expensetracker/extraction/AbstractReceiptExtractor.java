package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * Template shared by the vision adapters: API-key and media-type guards, the
 * model fallback chain ({@link ModelFallbackExecutor}), the confidence check
 * and the single final warning. Subclasses only build the request for one
 * model and turn its reply into an {@link ExtractionPayload}, throwing
 * {@link ModelResponseException} when the reply is unusable so the next model
 * is tried.
 *
 * <p>Never throws: every failure degrades to {@link ExtractionResult#unreadable()}
 * (spec: "Extraction Failure Fallback"). Logs carry only statuses and
 * exception summaries, never the key, the image or the response body.
 */
abstract class AbstractReceiptExtractor implements ReceiptExtractor {

    /**
     * Wording used in logs.
     *
     * @param provider short provider name used for the key, e.g. "Gemini"
     * @param apiName  e.g. "Gemini API"
     * @param replyName e.g. "Gemini" in "could not parse Gemini response"
     * @param keyProperty e.g. "gemini.api-key"
     * @param keyEnv e.g. "GEMINI_API_KEY"
     */
    record Labels(String provider, String apiName, String replyName, String keyProperty, String keyEnv) {
    }

    private final Logger log;
    private final Labels labels;
    private final boolean apiKeyConfigured;
    private final ModelFallbackExecutor fallback;

    AbstractReceiptExtractor(Logger log, Labels labels, String apiKey, List<String> models, RetryPolicy policy,
                             ModelFallbackExecutor.Sleeper sleeper, DoubleSupplier jitter, LongSupplier clockMillis) {
        this.log = log;
        this.labels = labels;
        this.apiKeyConfigured = apiKey != null && !apiKey.isBlank();
        this.fallback = new ModelFallbackExecutor(labels.provider(), log, models, policy, sleeper, jitter,
                clockMillis);
        if (!apiKeyConfigured) {
            log.warn("{} ({}) is not set: receipt extraction is disabled and every upload will fall back to "
                    + "manual entry", labels.keyProperty(), labels.keyEnv());
        }
    }

    final boolean apiKeyConfigured() {
        return apiKeyConfigured;
    }

    final List<String> models() {
        return fallback.models();
    }

    final long retryDelay(int retry, org.springframework.http.HttpHeaders headers) {
        return fallback.retryDelay(retry, headers);
    }

    /**
     * Calls one model and parses its reply.
     *
     * @throws ModelResponseException when the reply is unusable (tries the next model)
     */
    abstract ExtractionPayload extractWith(String model, byte[] image, String mediaType, List<String> knownCategories);

    @Override
    public final ExtractionResult extract(byte[] image, String mediaType, List<String> knownCategories) {
        if (!apiKeyConfigured) {
            log.warn("Receipt extraction skipped: no {} API key configured (set {})", labels.provider(),
                    labels.keyEnv());
            return ExtractionResult.unreadable();
        }
        if (!ReceiptExtractor.isSupportedMediaType(mediaType)) {
            log.warn("Receipt extraction skipped: unsupported media type {}", mediaType);
            return ExtractionResult.unreadable();
        }
        String normalizedType = ReceiptExtractor.normalizeMediaType(mediaType);
        try {
            return fallback.execute(model -> toResult(extractWith(model, image, normalizedType, knownCategories)));
        } catch (RestClientResponseException e) {
            log.warn("Receipt extraction failed: {} returned HTTP {}", labels.apiName(), e.getStatusCode().value());
        } catch (RestClientException e) {
            log.warn("Receipt extraction failed: could not call {} ({}: {})", labels.apiName(),
                    e.getClass().getSimpleName(), e.getMessage());
        } catch (ModelResponseException e) {
            log.warn("Receipt extraction failed: could not parse {} response ({}: {})", labels.replyName(),
                    e.getClass().getSimpleName(), e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Receipt extraction failed unexpectedly ({})", e.getClass().getSimpleName(), e);
        }
        return ExtractionResult.unreadable();
    }

    /**
     * Low confidence means the photo itself was unreadable (not the model's
     * fault), so it is not retried; malformed fields are a model problem.
     */
    private ExtractionResult toResult(ExtractionPayload payload) {
        if (!payload.isReadable()) {
            log.info("Receipt extraction confidence {} below threshold {}, falling back to manual entry",
                    payload.confidenceOrZero(), ExtractionPayload.READABLE_CONFIDENCE_THRESHOLD);
            return ExtractionResult.unreadable();
        }
        try {
            return payload.toReadableResult();
        } catch (NumberFormatException | DateTimeParseException e) {
            throw new ModelResponseException("Invalid total or date in extraction payload", e);
        }
    }

    /** Reads the JSON payload, mapping malformed JSON to {@link ModelResponseException}. */
    static ExtractionPayload readPayload(ObjectMapper objectMapper, String json, String replyName) {
        try {
            return objectMapper.readValue(json, ExtractionPayload.class);
        } catch (JsonProcessingException e) {
            throw new ModelResponseException("Malformed extraction payload from " + replyName, e);
        }
    }
}
