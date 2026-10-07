package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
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
    private static final String GOOD_PAYLOAD = "{\"merchant\":\"Mercadona\",\"total\":\"42.50\","
            + "\"date\":\"2026-06-10\",\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.92}";

    private MockRestServiceServer server;
    private GeminiReceiptExtractor extractor;

    private void buildExtractor(String apiKey) {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        extractor = new GeminiReceiptExtractor(builder, new ObjectMapper(), apiKey,
                GeminiReceiptExtractor.DEFAULT_MODEL);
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
    void extract_skipsThoughtPartsAndDefaultsCurrency() {
        buildExtractor(API_KEY);
        String payload = "{\"merchant\":\"Farmacia\",\"total\":\"12.00\",\"date\":\"2026-06-11\","
                + "\"category\":\"Farmacia\",\"confidence\":0.8}";
        String body = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"thinking...\",\"thought\":true},"
                + "{\"text\":\"" + payload.replace("\"", "\\\"") + "\"}]},\"finishReason\":\"STOP\"}]}";
        server.expect(requestTo(GENERATE_URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isTrue();
        assertThat(result.merchant()).isEqualTo("Farmacia");
        assertThat(result.currency()).isEqualTo("EUR");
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
        server.expect(requestTo(GENERATE_URL)).andRespond(withServerError());

        assertThat(extractor.extract(FAKE_IMAGE, "image/jpeg", List.of()).readable()).isFalse();
        assertThat(output).contains("Receipt extraction failed: Gemini API returned HTTP 500");
        assertThat(output).doesNotContain(API_KEY);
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
}
