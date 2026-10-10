package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@ExtendWith(OutputCaptureExtension.class)
class LogSanitizerTest {

    @Test
    void clean_replacesLineBreaksAndControlCharacters() {
        assertThat(LogSanitizer.clean("evil\r\nINFO forged line")).isEqualTo("evil??INFO forged line");
        assertThat(LogSanitizer.clean("a b\u0085c\u0000d\u001b[31m")).isEqualTo("a?b?c?d?[31m");
        assertThat(LogSanitizer.clean("tab\there")).isEqualTo("tab?here");
        assertThat(LogSanitizer.clean("Mercadona Árbol ñ €")).isEqualTo("Mercadona Árbol ñ €");
        assertThat(LogSanitizer.clean(null)).isEqualTo("null");
    }

    @Test
    void clean_truncatesLongValues() {
        String cleaned = LogSanitizer.clean("x".repeat(5_000));

        assertThat(cleaned).hasSize(LogSanitizer.MAX_LENGTH + 3).endsWith("...");
        assertThat(LogSanitizer.clean("y".repeat(LogSanitizer.MAX_LENGTH))).hasSize(LogSanitizer.MAX_LENGTH);
    }

    @Test
    void rejectedRedirectTarget_cannotBeUsedToForgeLogLines(CapturedOutput output) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/tone");
        request.setScheme("http");
        request.setServerName("127.0.0.1");
        request.setServerPort(8080);

        new ToneController(mock(TonePreferenceResolver.class)).setTone("angry",
                "https://evil.example.com\r\n2026-10-07 INFO forged entry", request, new MockHttpServletResponse());

        assertThat(output).contains("target: https://evil.example.com??2026-10-07 INFO forged entry");
        assertThat(output).doesNotContain("\n2026-10-07 INFO forged entry");
    }
}
