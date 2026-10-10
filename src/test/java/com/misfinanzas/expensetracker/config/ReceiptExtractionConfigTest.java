package com.misfinanzas.expensetracker.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.extraction.ManualOnlyReceiptExtractionService;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractorFactory;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.service.UserKeyReceiptExtractionService;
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
import static org.mockito.Mockito.mock;

class ReceiptExtractionConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ReceiptExtractionConfig.class)
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(UserAiSettingsRepository.class, () -> mock(UserAiSettingsRepository.class))
            .withBean(SecretCipher.class, () -> new SecretCipher(new byte[32]))
            .withBean(TransactionService.class, () -> mock(TransactionService.class));

    @Test
    void outsideDemo_usesTheUserKeyServiceAndAFactory() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ReceiptExtractionService.class).hasSingleBean(ReceiptExtractorFactory.class);
            assertThat(context.getBean(ReceiptExtractionService.class))
                    .isInstanceOf(UserKeyReceiptExtractionService.class);
            assertThat(context.getBean(ReceiptExtractionService.class).isDisabled()).isFalse();
        });
    }

    @Test
    void customModelAndTimeoutSettingsStillBuildTheFactory() {
        contextRunner.withPropertyValues("openrouter.base-url=http://localhost:11434/v1/", "openrouter.model=llava",
                        "openrouter.fallback-models=", "openrouter.read-timeout=60s", "gemini.read-timeout=750ms",
                        "gemini.connect-timeout=2s", "gemini.retry-window=10s", "gemini.fallback-models=")
                .run(context -> assertThat(context).hasSingleBean(ReceiptExtractorFactory.class));
    }

    @Test
    void anInsecureBaseUrlStopsTheStartup() {
        contextRunner.withPropertyValues("openrouter.base-url=http://evil.example.com/v1")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void inTheDemo_scanningIsManualOnlyWithNoCipherNeeded() {
        new ApplicationContextRunner()
                .withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("demo"))
                .withUserConfiguration(ReceiptExtractionConfig.class)
                .withBean(RestClient.Builder.class, RestClient::builder)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(ReceiptExtractionService.class);
                    assertThat(context.getBean(ReceiptExtractionService.class))
                            .isInstanceOf(ManualOnlyReceiptExtractionService.class);
                    assertThat(context).doesNotHaveBean(ReceiptExtractorFactory.class);
                });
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
                    .requestFactory(ReceiptExtractionConfig.timeoutRequestFactory(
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
