package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.domain.AiProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@ExtendWith(OutputCaptureExtension.class)
class ReceiptExtractorFactoryTest {

    private static final byte[] IMAGE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};
    private static final String GEMINI_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent";
    private static final String OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final RetryPolicy ONE_SHOT = new RetryPolicy(0, Duration.ofSeconds(5), Duration.ofSeconds(1));

    private MockRestServiceServer geminiServer;
    private MockRestServiceServer openRouterServer;
    private ReceiptExtractorFactory factory;

    @BeforeEach
    void buildFactory() {
        RestClient.Builder openRouter = RestClient.builder();
        RestClient.Builder gemini = RestClient.builder();
        openRouterServer = MockRestServiceServer.bindTo(openRouter).build();
        geminiServer = MockRestServiceServer.bindTo(gemini).build();
        factory = new ReceiptExtractorFactory(openRouter, gemini, new ObjectMapper(),
                new OpenAiCompatibleReceiptExtractor.Options(OpenAiCompatibleReceiptExtractor.DEFAULT_BASE_URL, "m",
                        List.of(), ONE_SHOT),
                new GeminiReceiptExtractor.Options(GeminiReceiptExtractor.DEFAULT_MODEL, List.of(), ONE_SHOT, "low"));
    }

    @Test
    void buildsTheAdapterOfTheChosenProvider() {
        assertThat(factory.create(AiProvider.GEMINI, "gemini-key-0123456789")).isInstanceOf(GeminiReceiptExtractor.class);
        assertThat(factory.create(AiProvider.OPENROUTER, "openrouter-key-0123456789"))
                .isInstanceOf(OpenAiCompatibleReceiptExtractor.class);
    }

    @Test
    void geminiKeyTravelsOnlyInItsOwnHeaderToTheFixedHost() {
        geminiServer.expect(requestTo(GEMINI_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "gemini-key-0123456789"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        ExtractionResult result = factory.create(AiProvider.GEMINI, "gemini-key-0123456789")
                .extract(IMAGE, "image/jpeg", List.of());

        assertThat(result.readable()).isFalse();
        geminiServer.verify();
    }

    @Test
    void openRouterKeyTravelsAsABearerToTheConfiguredHost() {
        openRouterServer.expect(requestTo(OPENROUTER_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer openrouter-key-0123456789"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        factory.create(AiProvider.OPENROUTER, "openrouter-key-0123456789").extract(IMAGE, "image/jpeg", List.of());

        openRouterServer.verify();
    }

    @Test
    void eachExtractorCarriesOnlyItsOwnKey() {
        geminiServer.expect(requestTo(GEMINI_URL)).andExpect(header("x-goog-api-key", "user-a-key-0123456789"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        geminiServer.expect(requestTo(GEMINI_URL)).andExpect(header("x-goog-api-key", "user-b-key-0123456789"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        ReceiptExtractor first = factory.create(AiProvider.GEMINI, "user-a-key-0123456789");
        ReceiptExtractor second = factory.create(AiProvider.GEMINI, "user-b-key-0123456789");
        first.extract(IMAGE, "image/jpeg", List.of());
        second.extract(IMAGE, "image/jpeg", List.of());

        geminiServer.verify();
    }

    @Test
    void refusesToBuildWithoutAKey() {
        assertThatThrownBy(() -> factory.create(AiProvider.GEMINI, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> factory.create(AiProvider.OPENROUTER, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAnInsecureBaseUrlAtStartup() {
        assertThatThrownBy(() -> new ReceiptExtractorFactory(RestClient.builder(), RestClient.builder(),
                new ObjectMapper(),
                new OpenAiCompatibleReceiptExtractor.Options("http://evil.example.com/v1", "m", List.of(), ONE_SHOT),
                GeminiReceiptExtractor.Options.defaults()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("https");
    }

    @Test
    void logsTheModelChainsOnceAtStartupNotPerRequest(CapturedOutput output) {
        int before = output.getOut().split("model chain", -1).length;

        factory.create(AiProvider.GEMINI, "gemini-key-0123456789");
        factory.create(AiProvider.GEMINI, "gemini-key-0123456789");

        assertThat(output.getOut().split("model chain", -1).length).isEqualTo(before);
    }
}
