package com.misfinanzas.expensetracker.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.extraction.ClaudeReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.GeminiReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.OpenAiCompatibleReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import com.sun.net.httpserver.HttpServer;
import org.springframework.web.client.ResourceAccessException;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReceiptExtractorConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ReceiptExtractorConfig.class)
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("gemini.api-key=", "anthropic.api-key=", "openrouter.api-key=");

    @Test
    void openRouterIsTheDefaultProvider_whenPropertyIsAbsent() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ReceiptExtractor.class);
            assertThat(context.getBean(ReceiptExtractor.class)).isInstanceOf(OpenAiCompatibleReceiptExtractor.class);
        });
    }

    @Test
    void openRouterProvider_selectsOpenAiCompatibleAdapter_withCustomSettings() {
        contextRunner.withPropertyValues("receipt.extractor.provider=openrouter",
                        "openrouter.base-url=http://localhost:11434/v1/", "openrouter.model=llava",
                        "openrouter.fallback-models=", "openrouter.read-timeout=60s")
                .run(context -> {
                    assertThat(context).hasSingleBean(ReceiptExtractor.class);
                    assertThat(context.getBean(ReceiptExtractor.class))
                            .isInstanceOf(OpenAiCompatibleReceiptExtractor.class);
                });
    }

    @Test
    void geminiProvider_selectsGeminiAdapter() {
        contextRunner.withPropertyValues("receipt.extractor.provider=gemini")
                .run(context -> assertThat(context.getBean(ReceiptExtractor.class))
                        .isInstanceOf(GeminiReceiptExtractor.class));
    }

    @Test
    void claudeProvider_selectsClaudeAdapter() {
        contextRunner.withPropertyValues("receipt.extractor.provider=claude")
                .run(context -> {
                    assertThat(context).hasSingleBean(ReceiptExtractor.class);
                    assertThat(context.getBean(ReceiptExtractor.class)).isInstanceOf(ClaudeReceiptExtractor.class);
                });
    }

    @Test
    void geminiBean_isBuiltWithCustomTimeouts() {
        contextRunner.withPropertyValues("receipt.extractor.provider=gemini", "gemini.read-timeout=750ms",
                        "gemini.connect-timeout=2s", "gemini.retry-window=10s", "gemini.fallback-models=")
                .run(context -> assertThat(context.getBean(ReceiptExtractor.class))
                        .isInstanceOf(GeminiReceiptExtractor.class));
    }

    @Test
    void timeoutRequestFactory_failsFastWhenServerIsSlowerThanReadTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(3_000);
                exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            RestClient client = RestClient.builder()
                    .requestFactory(ReceiptExtractorConfig.timeoutRequestFactory(
                            Duration.ofSeconds(1), Duration.ofMillis(300)))
                    .build();
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/slow";
            long start = System.nanoTime();

            assertThatThrownBy(() -> client.get().uri(url).retrieve().toBodilessEntity())
                    .isInstanceOf(ResourceAccessException.class);

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        } finally {
            server.stop(0);
        }
    }
}
