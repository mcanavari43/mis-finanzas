package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * No live network calls: {@link MockRestServiceServer} intercepts the
 * {@link RestClient.Builder} handed to the adapter.
 */
@ExtendWith(OutputCaptureExtension.class)
class OpenAiCompatibleReceiptExtractorTest {

    private static final byte[] FAKE_IMAGE = "not-a-real-png".getBytes();
    private static final String API_KEY = "fake-openrouter-key";
    private static final String COMPLETIONS_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final Duration CONNECT = Duration.ofSeconds(5);

    private static RetryPolicy policy(int maxRetries, int windowSeconds) {
        return new RetryPolicy(maxRetries, Duration.ofSeconds(windowSeconds), CONNECT);
    }

    private static final String GOOD_PAYLOAD = "{\"merchant\":\"Mercadona\",\"total\":\"42.50\","
            + "\"date\":\"2026-06-10\",\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.92}";

    private MockRestServiceServer server;
    private OpenAiCompatibleReceiptExtractor extractor;
    private final List<Long> sleeps = new ArrayList<>();
    private long nowMillis = 1_000_000;

    private void buildExtractor(String apiKey) {
        buildExtractor(apiKey, OpenAiCompatibleReceiptExtractor.Options.defaults());
    }

    private void buildExtractor(String apiKey, OpenAiCompatibleReceiptExtractor.Options options) {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(false).build();
        extractor = new OpenAiCompatibleReceiptExtractor(builder, new ObjectMapper(), apiKey, options,
                millis -> { sleeps.add(millis); nowMillis += millis; }, () -> 0.0, () -> nowMillis);
    }

    private static String completion(String content, String finishReason) {
        String escaped = content.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        return "{\"id\":\"gen-1\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\""
                + escaped + "\"},\"finish_reason\":\"" + finishReason + "\"}]}";
    }

    @Test
    void extract_sendsChatCompletionWithDataUrlBearerHeaderAndJsonMode() {
        buildExtractor(API_KEY);
        String expectedDataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(FAKE_IMAGE);

        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> assertThat(request.getURI().toString()).doesNotContain(API_KEY))
                .andExpect(header("Authorization", "Bearer " + API_KEY))
                .andExpect(header("X-Title", "Mis Finanzas"))
                .andExpect(jsonPath("$.model").value("google/gemma-4-31b-it:free"))
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andExpect(jsonPath("$.messages[0].role").value("user"))
                .andExpect(jsonPath("$.messages[0].content[0].type").value("text"))
                .andExpect(jsonPath("$.messages[0].content[0].text").isString())
                .andExpect(jsonPath("$.messages[0].content[1].type").value("image_url"))
                .andExpect(jsonPath("$.messages[0].content[1].image_url.url").value(expectedDataUrl))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "stop"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/PNG; charset=binary", List.of());

        server.verify();
        assertThat(result.readable()).isTrue();
    }

    @Test
    void extract_mapsSuccessfulResponseToExtractionResult() {
        buildExtractor(API_KEY);
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "stop"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of("Supermercado"));

        assertThat(result.readable()).isTrue();
        assertThat(result.merchant()).isEqualTo("Mercadona");
        assertThat(result.total()).isEqualByComparingTo("42.50");
        assertThat(result.date()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(result.category()).isEqualTo("Supermercado");
        assertThat(result.currency()).isEqualTo("EUR");
    }

    @Test
    void extract_parsesJsonWrappedInMarkdownFences() {
        buildExtractor(API_KEY);
        String fenced = "Here is the data:\n```json\n" + GOOD_PAYLOAD + "\n```";
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion(fenced, "stop"), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isTrue();
        assertThat(result.merchant()).isEqualTo("Mercadona");
    }

    @Test
    void extractJson_unwrapsFencesAndSurroundingProse() {
        assertThat(OpenAiCompatibleReceiptExtractor.extractJson("```\n{\"a\":1}\n```")).isEqualTo("{\"a\":1}");
        assertThat(OpenAiCompatibleReceiptExtractor.extractJson("Sure! {\"a\":1} Done.")).isEqualTo("{\"a\":1}");
        assertThat(OpenAiCompatibleReceiptExtractor.extractJson(" {\"a\":1} ")).isEqualTo("{\"a\":1}");
    }

    @Test
    void extract_fallsBackToNextFreeModel_onTransientErrors(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(jsonPath("$.model").value("google/gemma-4-31b-it:free"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(jsonPath("$.model").value("thinkingmachines/inkling:free"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(jsonPath("$.model").value("google/gemma-4-26b-a4b-it:free"))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "stop"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();

        server.verify();
        assertThat(sleeps).containsExactly(300L, 300L);
        assertThat(output).contains("model google/gemma-4-31b-it:free failed on attempt 1 with HTTP 429")
                .contains("model google/gemma-4-26b-a4b-it:free answered on attempt 3")
                .doesNotContain(API_KEY);
    }

    @Test
    void extract_treatsErrorObjectInOkResponseAsTransientFailure() {
        buildExtractor(API_KEY);
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess("{\"error\":{\"code\":429,\"message\":\"Rate limit exceeded\"}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "stop"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void extract_givesUpAfterChainPlusOneRetry_andLogsFinalStatus(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(ExpectedCount.times(6), requestTo(COMPLETIONS_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        assertThat(sleeps).containsExactly(300L, 300L, 1_000L, 300L, 300L);
        assertThat(output).contains("Receipt extraction failed: OpenAI-compatible API returned HTTP 503");
    }

    @Test
    void extract_doesNotFallBack_onAuthError() {
        buildExtractor(API_KEY);
        server.expect(ExpectedCount.once(), requestTo(COMPLETIONS_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        assertThat(sleeps).isEmpty();
    }

    @Test
    void extract_fallsBackToNextModel_whenReplyIsTruncatedEmptyOrNotJson() {
        buildExtractor(API_KEY);
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "length"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion("I cannot read this receipt.", "stop"),
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "stop"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void extract_returnsUnreadableAndLogs_whenEveryModelGivesAnUnusableReply(CapturedOutput output) {
        buildExtractor(API_KEY, new OpenAiCompatibleReceiptExtractor.Options(
                OpenAiCompatibleReceiptExtractor.DEFAULT_BASE_URL, "model-a", List.of("model-b"), policy(1, 25)));
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess("{\"choices\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess(completion("  ", "stop"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify();
        assertThat(sleeps).containsExactly(300L); // unusable replies are not retried after a backoff
        assertThat(output).contains("could not parse OpenAI-compatible response");
    }

    @Test
    void extract_errorObjectsInOkReplies_followTheHttpStatusRules(CapturedOutput output) {
        buildExtractor(API_KEY);
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess("{\"error\":{\"code\":404,\"message\":\"No endpoints found\"}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(COMPLETIONS_URL))
                .andRespond(withSuccess("{\"error\":{\"code\":401,\"message\":\"User not found\"}}",
                        MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();

        server.verify(); // the 401 stopped the chain before the third model
        assertThat(output).contains("rejected the API key (HTTP 401): invalid API key");
    }

    @Test
    void validatedBaseUrl_allowsHttpsAndLoopbackHttpOnly() {
        assertThat(OpenAiCompatibleReceiptExtractor.validatedBaseUrl("https://api.mistral.ai/v1/"))
                .isEqualTo("https://api.mistral.ai/v1");
        assertThat(OpenAiCompatibleReceiptExtractor.validatedBaseUrl("http://localhost:11434/v1"))
                .isEqualTo("http://localhost:11434/v1");
        assertThat(OpenAiCompatibleReceiptExtractor.validatedBaseUrl("http://127.0.0.1:11434/v1")).isNotBlank();
        assertThat(OpenAiCompatibleReceiptExtractor.validatedBaseUrl("http://[::1]:11434/v1")).isNotBlank();
        assertThat(OpenAiCompatibleReceiptExtractor.validatedBaseUrl(" ")).isEqualTo(
                OpenAiCompatibleReceiptExtractor.DEFAULT_BASE_URL);

        for (String unsafe : List.of("http://example.com/v1", "http://192.168.1.10:11434/v1", "ftp://host/v1",
                "localhost:11434", "https:///v1")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> OpenAiCompatibleReceiptExtractor.validatedBaseUrl(unsafe))
                    .as(unsafe)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("must use https");
        }
    }

    @Test
    void constructor_rejectsPlainHttpRemoteBaseUrl() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> buildExtractor(API_KEY,
                        new OpenAiCompatibleReceiptExtractor.Options("http://evil.example.com/v1", "m", List.of(),
                                policy(0, 25))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void extract_usesConfiguredBaseUrl_forOtherOpenAiCompatibleServers() {
        buildExtractor(API_KEY, new OpenAiCompatibleReceiptExtractor.Options("http://localhost:11434/v1/",
                "llava", List.of(), policy(0, 25)));
        server.expect(requestTo("http://localhost:11434/v1/chat/completions"))
                .andExpect(jsonPath("$.model").value("llava"))
                .andRespond(withSuccess(completion(GOOD_PAYLOAD, "stop"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(FAKE_IMAGE, "image/webp", List.of()).readable()).isTrue();
        server.verify();
    }

    @Test
    void extract_returnsUnreadableWithoutCallingApi_andLogsClearly_whenApiKeyIsBlank(CapturedOutput output) {
        buildExtractor(" ");

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        server.verify();
        assertThat(result.readable()).isFalse();
        assertThat(output).contains("no OpenAI-compatible API key configured");
    }

    @Test
    void extract_returnsUnreadableWithoutCallingApi_whenMediaTypeIsUnsupported() {
        buildExtractor(API_KEY);

        assertThat(extractor.extract(FAKE_IMAGE, "image/heic", List.of()).readable()).isFalse();
        server.verify();
    }
}
