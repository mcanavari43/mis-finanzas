package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * No live network calls: {@link MockRestServiceServer} is bound to the
 * {@link RestClient.Builder} handed to the adapter, so Gemini is never reached.
 */
@ExtendWith(OutputCaptureExtension.class)
class GeminiReceiptExtractorTest {

    private static final byte[] FAKE_IMAGE = "not-a-real-jpeg".getBytes();
    private static final String API_KEY = "fake-gemini-key";
    private static final String GENERATE_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent";
    private static final Duration CONNECT = Duration.ofSeconds(5);

    private static RetryPolicy policy(int maxRetries, int windowSeconds) {
        return new RetryPolicy(maxRetries, Duration.ofSeconds(windowSeconds), CONNECT);
    }

    private static final String GOOD_PAYLOAD = "{\"merchant\":\"Mercadona\",\"total\":\"42.50\","
            + "\"date\":\"2026-06-10\",\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.92}";

    private MockRestServiceServer server;
    private GeminiReceiptExtractor extractor;
    private final List<Long> sleeps = new ArrayList<>();
    private long nowMillis = 1_000_000;

    /** Single-model chain retried up to three times: the plain backoff path. */
    private void buildExtractor(String apiKey) {
        buildExtractor(apiKey, new GeminiReceiptExtractor.Options(GeminiReceiptExtractor.DEFAULT_MODEL, List.of(),
                policy(3, 60), "low"));
    }

    private void buildExtractor(String apiKey, GeminiReceiptExtractor.Options options) {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        // Recording sleeper on a fake clock and zero jitter: waits are observable and never real.
        extractor = new GeminiReceiptExtractor(builder, new ObjectMapper(), apiKey, options,
                millis -> { sleeps.add(millis); nowMillis += millis; }, () -> 0.0, () -> nowMillis);
    }

    private static String candidateResponse(String text, String finishReason) {
        return "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\""
                + text.replace("\"", "\\\"") + "\"}]},\"finishReason\":\"" + finishReason + "\"}]}";
    }

    @Test
    void extract_sendsInlineImageWithRealMimeTypeJsonModeAndHeaderKeyNotInUrl() {
        buildExtractor(API_KEY);

        server.expect(requestTo(GENERATE_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> assertThat(request.getURI().toString()).doesNotContain(API_KEY))
                .andExpect(request -> assertThat(request.getURI().getQuery()).isNull())
                .andExpect(header("x-goog-api-key", API_KEY))
                .andExpect(jsonPath("$.contents[0].parts[0].inline_data.mime_type").value("image/png"))
                .andExpect(jsonPath("$.contents[0].parts[0].inline_data.data")
                        .value(Base64.getEncoder().encodeToString(FAKE_IMAGE)))
                .andExpect(jsonPath("$.contents[0].parts[1].text").isString())
                .andExpect(jsonPath("$.generationConfig.responseMimeType").value("application/json"))
                .andExpect(jsonPath("$.generationConfig.responseJsonSchema.type").value("object"))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/PNG; charset=binary", List.of());

        server.verify();
        assertThat(result.readable()).isTrue();
    }

    @Test
    void extract_mapsSuccessfulHighConfidenceResponseToExtractionResult() {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of("Supermercado"));

        assertThat(result.readable()).isTrue();
        assertThat(result.merchant()).isEqualTo("Mercadona");
        assertThat(result.total()).isEqualByComparingTo("42.50");
        assertThat(result.date()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(result.category()).isEqualTo("Supermercado");
        assertThat(result.currency()).isEqualTo("EUR");
        assertThat(result.confidence()).isEqualTo(0.92);
    }

    @Test
    void extract_skipsThoughtPartsAndLeavesAMissingCurrencyToTheCaller() {
        buildExtractor(API_KEY);
        String payload = "{\"merchant\":\"Farmacia\",\"total\":\"12.00\",\"date\":\"2026-06-11\","
                + "\"category\":\"Farmacia\",\"confidence\":0.8}";
        String body = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"thinking...\",\"thought\":true},"
                + "{\"text\":\"" + payload.replace("\"", "\\\"") + "\"}]},\"finishReason\":\"STOP\"}]}";
        server.expect(requestTo(GENERATE_URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isTrue();
        assertThat(result.merchant()).isEqualTo("Farmacia");
        // No currency on the receipt: the controller fills in the user's default, not this layer.
        assertThat(result.currency()).isNull();
    }

    @Test
    void extract_returnsUnreadable_whenConfidenceBelowThreshold() {
        buildExtractor(API_KEY);
        String payload = "{\"merchant\":\"?\",\"total\":\"0\",\"date\":\"2026-06-10\",\"confidence\":0.2}";
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(payload, "STOP"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result).isEqualTo(ExtractionResult.unreadable());
    }

    @Test
    void extract_returnsUnreadableAndLogs_whenNoCandidates(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess("{\"candidates\":[]}", MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("could not parse Gemini response").contains("No candidates");
    }

    @Test
    void extract_returnsUnreadableAndLogs_whenPromptIsBlocked(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}",
                        MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("Prompt blocked by Gemini: SAFETY");
    }

    @Test
    void extract_returnsUnreadableAndLogs_whenFinishReasonIsNotStop(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "MAX_TOKENS"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("Gemini finished with reason MAX_TOKENS");
    }

    @Test
    void extract_returnsUnreadableAndLogs_whenPayloadIsNotJson(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse("sorry, unreadable", "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("could not parse Gemini response");
    }

    @Test
    void extract_logsHttpStatusWithoutSecrets_whenApiReturnsError(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(ExpectedCount.times(4), requestTo(GENERATE_URL)).andRespond(withServerError());

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("Receipt extraction failed: Gemini API returned HTTP 500");
        assertThat(output).doesNotContain(API_KEY);
    }

    @Test
    void extract_logsOnlyTheExceptionType_whenTheCallFailsBeforeAnHttpStatus(CapturedOutput output) {
        buildExtractor(API_KEY);
        // A transport error message can echo request details (URL, headers):
        // it must never reach the log, only the exception type.
        server.expect(ExpectedCount.manyTimes(), requestTo(GENERATE_URL)).andRespond(request -> {
            throw new org.springframework.web.client.ResourceAccessException(
                    "I/O error on POST with SENSITIVE-REQUEST-DETAIL");
        });

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("could not call Gemini API (ResourceAccessException)");
        assertThat(output).doesNotContain("SENSITIVE-REQUEST-DETAIL");
    }

    @Test
    void extract_returnsUnreadable_whenApiRejectsRequest() {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThat(extractor.extract(FAKE_IMAGE, "image/gif", List.of()).readable()).isFalse();
    }

    @Test
    void extract_returnsUnreadableWithoutCallingApi_whenMediaTypeIsUnsupported() {
        buildExtractor(API_KEY);

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/heic", List.of());

        server.verify();
        assertThat(result.readable()).isFalse();
    }

    @Test
    void extract_returnsUnreadableWithoutCallingApi_andLogsClearly_whenApiKeyIsBlank(CapturedOutput output) {
        buildExtractor("  ");

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        server.verify();
        assertThat(result.readable()).isFalse();
        assertThat(output).contains("no Gemini API key configured");
    }

    @Test
    void extract_retriesTransient503_thenSucceeds(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        server.verify();
        assertThat(result.readable()).isTrue();
        assertThat(sleeps).containsExactly(1_000L);
        assertThat(output).contains("Gemini model gemini-3.8-flash failed on attempt 1 with HTTP 503");
        assertThat(output).doesNotContain(API_KEY);
    }

    @Test
    void extract_fallsBackToUnreadable_afterFourAttemptsOf503(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(ExpectedCount.times(4), requestTo(GENERATE_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        server.verify();
        assertThat(result.readable()).isFalse();
        assertThat(sleeps).containsExactly(1_000L, 2_000L, 4_000L);
        assertThat(output).contains("Receipt extraction failed: Gemini API returned HTTP 503");
    }

    @Test
    void extract_doesNotRetryClientErrors() {
        buildExtractor(API_KEY);
        server.expect(ExpectedCount.once(), requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        assertThat(sleeps).isEmpty();
    }

    @Test
    void extract_honorsRetryAfterHeader_cappedAtFiveSeconds() {
        buildExtractor(API_KEY);
        HttpHeaders shortWait = new HttpHeaders();
        shortWait.add(HttpHeaders.RETRY_AFTER, "2");
        HttpHeaders longWait = new HttpHeaders();
        longWait.add(HttpHeaders.RETRY_AFTER, "60");
        server.expect(requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(shortWait));
        server.expect(requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(longWait));
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();

        server.verify();
        assertThat(sleeps).containsExactly(2_000L, 5_000L);
    }

    @Test
    void retryDelay_addsBoundedJitterToExponentialBackoff() {
        RestClient.Builder builder = RestClient.builder();
        GeminiReceiptExtractor withJitter = new GeminiReceiptExtractor(builder, new ObjectMapper(), API_KEY,
                GeminiReceiptExtractor.Options.defaults(), millis -> { }, () -> 0.999, () -> 0L);

        assertThat(withJitter.retryDelay(1, null)).isBetween(1_000L, 1_250L);
        assertThat(withJitter.retryDelay(3, null)).isBetween(4_000L, 4_250L);
    }

    @Test
    void extract_retriesReadTimeout_thenSucceeds() {
        buildExtractor(API_KEY);
        server.expect(requestTo(GENERATE_URL)).andRespond(request -> {
            throw new java.net.SocketTimeoutException("Read timed out");
        });
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();

        server.verify();
        assertThat(sleeps).containsExactly(1_000L);
    }

    // ---------- Fallback model chain ----------

    private static final String FALLBACK_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent";
    private static final String SECOND_FALLBACK_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.7-flash:generateContent";

    private void buildChainExtractor(int maxRetries, Duration window) {
        buildExtractor(API_KEY, new GeminiReceiptExtractor.Options(GeminiReceiptExtractor.DEFAULT_MODEL,
                List.of("gemini-3.5-flash", " gemini-3.7-flash ", "", "gemini-3.8-flash"),
                new RetryPolicy(maxRetries, window, CONNECT),
                "low"));
    }

    @Test
    void extract_fallsBackToNextModelAfterShortPause_whenPrimaryIsOverloaded(CapturedOutput output) {
        buildChainExtractor(1, Duration.ofSeconds(25));
        server.expect(requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(FALLBACK_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        server.verify();
        assertThat(result.readable()).isTrue();
        assertThat(sleeps).containsExactly(GeminiReceiptExtractor.FALLBACK_PAUSE_MILLIS);
        assertThat(output).contains("Gemini model gemini-3.8-flash failed on attempt 1 with HTTP 503")
                .contains("Gemini model gemini-3.5-flash answered on attempt 2");
    }

    @Test
    void extract_fallsBackOnTimeoutAnd429_thenRetriesWholeChainOnceWithBackoff() {
        buildChainExtractor(1, Duration.ofSeconds(25));
        server.expect(requestTo(GENERATE_URL)).andRespond(request -> {
            throw new java.net.SocketTimeoutException("Read timed out");
        });
        server.expect(requestTo(FALLBACK_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(SECOND_FALLBACK_URL)).andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT));
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();

        server.verify();
        assertThat(sleeps).containsExactly(300L, 300L, 1_000L);
    }

    @Test
    void extract_givesUpAfterChainPlusOneRetry_whenEveryModelKeepsFailing(CapturedOutput output) {
        buildChainExtractor(1, Duration.ofSeconds(25));
        server.expect(ExpectedCount.times(2), requestTo(GENERATE_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(ExpectedCount.times(2), requestTo(FALLBACK_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(ExpectedCount.times(2), requestTo(SECOND_FALLBACK_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        assertThat(sleeps).containsExactly(300L, 300L, 1_000L, 300L, 300L);
        assertThat(output).contains("Receipt extraction failed: Gemini API returned HTTP 503");
    }

    @Test
    void extract_fallsThroughRetiredOrForbiddenModels_withoutRetryingThem() {
        buildChainExtractor(1, Duration.ofSeconds(25));
        server.expect(ExpectedCount.once(), requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(ExpectedCount.once(), requestTo(FALLBACK_URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        server.expect(ExpectedCount.once(), requestTo(SECOND_FALLBACK_URL))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        // No whole-chain backoff retry: none of these failures is transient.
        assertThat(sleeps).containsExactly(300L, 300L);
    }

    @Test
    void extract_failsFastOnInvalidKey_withoutTryingOtherModels(CapturedOutput output) {
        buildChainExtractor(1, Duration.ofSeconds(25));
        server.expect(ExpectedCount.once(), requestTo(GENERATE_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        assertThat(sleeps).isEmpty();
        assertThat(output).contains("Gemini rejected the API key (HTTP 401): invalid API key")
                .doesNotContain(API_KEY);
    }

    @Test
    void extract_fallsBackToNextModel_whenReplyIsUnusable() {
        buildChainExtractor(1, Duration.ofSeconds(25));
        server.expect(requestTo(GENERATE_URL))
                .andRespond(withSuccess("{\"candidates\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(FALLBACK_URL))
                .andRespond(withSuccess(candidateResponse("not json", "STOP"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(SECOND_FALLBACK_URL))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void extract_startsNoAttemptThatCannotFitInTheRetryWindow() {
        buildChainExtractor(1, Duration.ofSeconds(25));
        // A slow 503 taking 20s leaves 5s, less than connect (5s) + minimum read budget (5s).
        server.expect(ExpectedCount.once(), requestTo(GENERATE_URL)).andRespond(request -> {
            nowMillis += 20_000;
            return withStatus(HttpStatus.SERVICE_UNAVAILABLE).createResponse(request);
        });

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        assertThat(sleeps).isEmpty();
    }

    @Test
    void extract_worstCaseStaysWithinWindowPlusReadTimeoutMinusMinimumReadBudget() {
        buildChainExtractor(1, Duration.ofSeconds(25));
        long start = nowMillis;
        int[] calls = {0};
        // Fast 503s (3s each) until the last attempt that still fits, which hangs for the full 20s read timeout.
        server.expect(ExpectedCount.manyTimes(), request -> { }).andRespond(request -> {
            calls[0]++;
            long remaining = start + 25_000 - nowMillis;
            nowMillis += remaining < 15_000 ? 20_000 : 3_000;
            return withStatus(HttpStatus.SERVICE_UNAVAILABLE).createResponse(request);
        });

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        long bound = 25_000 + 20_000 - RetryPolicy.MIN_READ_BUDGET.toMillis();
        assertThat(nowMillis - start).isLessThanOrEqualTo(bound);
        assertThat(calls[0]).isGreaterThan(3); // the whole-chain retry did run
    }

    @Test
    void options_chainPutsPrimaryFirstAndDropsBlanksAndDuplicates() {
        GeminiReceiptExtractor.Options options = new GeminiReceiptExtractor.Options(" gemini-3.8-flash",
                GeminiReceiptExtractor.parseModelList("gemini-3.5-flash, ,gemini-3.8-flash,gemini-3.7-flash"),
                policy(1, 25), "low");

        assertThat(options.chain()).containsExactly("gemini-3.8-flash", "gemini-3.5-flash", "gemini-3.7-flash");
        assertThat(GeminiReceiptExtractor.Options.defaults().chain())
                .containsExactly("gemini-3.8-flash", "gemini-3.5-flash", "gemini-3.7-flash");
    }

    // ---------- Thinking control ----------

    @Test
    void extract_sendsThinkingLevelPerModel_raisingMinimalWhereUnsupported() {
        buildExtractor(API_KEY, new GeminiReceiptExtractor.Options(GeminiReceiptExtractor.DEFAULT_MODEL,
                List.of("gemini-3.5-flash"), policy(0, 25), "minimal"));
        server.expect(requestTo(GENERATE_URL))
                .andExpect(jsonPath("$.generationConfig.thinkingConfig.thinkingLevel").value("LOW"))
                .andExpect(jsonPath("$.generationConfig.thinkingConfig.thinkingBudget").doesNotExist())
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(FALLBACK_URL))
                .andExpect(jsonPath("$.generationConfig.thinkingConfig.thinkingLevel").value("MINIMAL"))
                .andExpect(jsonPath("$.generationConfig.responseMimeType").value("application/json"))
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void extract_sendsThinkingBudgetInsteadOfLevel_toGemini2Models() {
        buildExtractor(API_KEY, new GeminiReceiptExtractor.Options("gemini-2.5-flash", List.of(),
                policy(0, 25), "minimal"));
        server.expect(requestTo(
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"))
                .andExpect(jsonPath("$.generationConfig.thinkingConfig.thinkingBudget").value(0))
                .andExpect(jsonPath("$.generationConfig.thinkingConfig.thinkingLevel").doesNotExist())
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void extract_omitsThinkingConfig_whenTurnedOff() {
        buildExtractor(API_KEY, new GeminiReceiptExtractor.Options(GeminiReceiptExtractor.DEFAULT_MODEL, List.of(),
                policy(0, 25), "off"));
        server.expect(requestTo(GENERATE_URL))
                .andExpect(jsonPath("$.generationConfig.thinkingConfig").doesNotExist())
                .andRespond(withSuccess(candidateResponse(GOOD_PAYLOAD, "STOP"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void thinkingConfig_mapsLevelsPerModelFamily() {
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-3.8-flash", "low"))
                .isEqualTo(java.util.Map.of("thinkingLevel", "LOW"));
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-3.7-flash", "MINIMAL"))
                .isEqualTo(java.util.Map.of("thinkingLevel", "LOW"));
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-3.6-flash", "minimal"))
                .isEqualTo(java.util.Map.of("thinkingLevel", "MINIMAL"));
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-3.5-flash", " high "))
                .isEqualTo(java.util.Map.of("thinkingLevel", "HIGH"));
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-2.5-pro", "minimal"))
                .isEqualTo(java.util.Map.of("thinkingBudget", 128));
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-2.5-flash", "medium"))
                .isEqualTo(java.util.Map.of("thinkingBudget", 8192));
        assertThat(GeminiReceiptExtractor.thinkingConfig("learnlm-1.5-pro", "low")).isNull();
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-3.8-flash", "")).isNull();
        assertThat(GeminiReceiptExtractor.thinkingConfig("gemini-3.8-flash", "extreme")).isNull();
    }
}
