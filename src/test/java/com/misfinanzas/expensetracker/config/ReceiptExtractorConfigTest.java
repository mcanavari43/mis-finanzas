package com.misfinanzas.expensetracker.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.extraction.ClaudeReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.GeminiReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptExtractorConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ReceiptExtractorConfig.class)
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("gemini.api-key=", "anthropic.api-key=");

    @Test
    void geminiIsTheDefaultProvider_whenPropertyIsAbsent() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ReceiptExtractor.class);
            assertThat(context.getBean(ReceiptExtractor.class)).isInstanceOf(GeminiReceiptExtractor.class);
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
}
