package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * No live network calls: every test binds {@link MockRestServiceServer} to
 * the {@link RestClient.Builder} passed into the adapter, so the HTTP layer
 * is fully intercepted and Anthropic is never actually reached.
 */
class ClaudeReceiptExtractorTest {

    private static final byte[] FAKE_IMAGE = "not-a-real-jpeg".getBytes();
    private static final String MESSAGES_URL = "https://api.anthropic.com/v1/messages";

    private MockRestServiceServer server;
    private ClaudeReceiptExtractor extractor;

    private void buildExtractor() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        extractor = new ClaudeReceiptExtractor(builder, new ObjectMapper(), "fake-api-key",
                "claude-3-5-sonnet-20241022");
    }

    private String claudeMessageResponse(String innerJsonPayload) {
        String escapedInner = innerJsonPayload.replace("\"", "\\\"");
        return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"" + escapedInner + "\"}]}";
    }

    @Test
    void extract_mapsSuccessfulHighConfidenceResponseToExtractionResult() {
        buildExtractor();
        String innerJson = "{\"merchant\":\"Mercadona\",\"total\":\"42.50\",\"date\":\"2026-06-10\","
                + "\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.92}";

        server.expect(requestTo(MESSAGES_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(claudeMessageResponse(innerJson), MediaType.APPLICATION_JSON));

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
    void extract_returnsUnreadable_whenConfidenceBelowThreshold() {
        buildExtractor();
        String innerJson = "{\"merchant\":\"?\",\"total\":\"0\",\"date\":\"2026-06-10\","
                + "\"category\":null,\"currency\":\"EUR\",\"confidence\":0.2}";

        server.expect(requestTo(MESSAGES_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(claudeMessageResponse(innerJson), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isFalse();
        assertThat(result.merchant()).isNull();
        assertThat(result.total()).isNull();
        assertThat(result.date()).isNull();
        assertThat(result.category()).isNull();
        assertThat(result.currency()).isNull();
        assertThat(result.confidence()).isZero();
    }

    @Test
    void extract_returnsUnreadable_whenHttpCallFails() {
        buildExtractor();

        server.expect(requestTo(MESSAGES_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isFalse();
        assertThat(result.merchant()).isNull();
        assertThat(result.confidence()).isZero();
    }

    @Test
    void extract_defaultsCurrencyToEur_whenMissingFromPayload() {
        buildExtractor();
        String innerJson = "{\"merchant\":\"Farmacia Central\",\"total\":\"12.00\","
                + "\"date\":\"2026-06-11\",\"category\":\"Farmacia\",\"confidence\":0.8}";

        server.expect(requestTo(MESSAGES_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(claudeMessageResponse(innerJson), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isTrue();
        assertThat(result.currency()).isEqualTo("EUR");
    }

    @Test
    void extract_sendsUploadContentTypeAsImageMediaType() {
        buildExtractor();
        String innerJson = "{\"merchant\":\"Mercadona\",\"total\":\"1.00\",\"date\":\"2026-06-10\","
                + "\"category\":\"Supermercado\",\"currency\":\"EUR\",\"confidence\":0.9}";

        server.expect(requestTo(MESSAGES_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content[0].type").value("image"))
                .andExpect(jsonPath("$.messages[0].content[0].source.type").value("base64"))
                .andExpect(jsonPath("$.messages[0].content[0].source.media_type").value("image/png"))
                .andRespond(withSuccess(claudeMessageResponse(innerJson), MediaType.APPLICATION_JSON));

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/PNG; charset=binary", List.of());

        server.verify();
        assertThat(result.readable()).isTrue();
    }

    @Test
    void extract_returnsUnreadableWithoutCallingApi_whenMediaTypeIsUnsupported() {
        buildExtractor();

        ExtractionResult result = extractor.extract(FAKE_IMAGE, "image/heic", List.of());

        server.verify();
        assertThat(result.readable()).isFalse();
    }
}
