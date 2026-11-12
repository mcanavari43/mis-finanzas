package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IngestBodyLimitRequestTest {

    private static MockHttpServletRequest bodyOf(int bytes) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ingest/expenses");
        request.setContent("a".repeat(bytes).getBytes());
        return request;
    }

    @Test
    void aBodyWithinTheLimitReadsInFull() throws IOException {
        var request = new IngestBodyLimitRequest(bodyOf(100), 100);

        assertThat(request.getInputStream().readAllBytes()).hasSize(100);
    }

    @Test
    void aBodyPastTheLimitFailsThroughTheInputStream() {
        var request = new IngestBodyLimitRequest(bodyOf(101), 100);

        assertThatThrownBy(() -> request.getInputStream().readAllBytes())
                .isInstanceOf(IngestPayloadTooLargeException.class);
    }

    @Test
    void aBodyPastTheLimitFailsThroughTheReader() {
        var request = new IngestBodyLimitRequest(bodyOf(101), 100);

        assertThatThrownBy(() -> request.getReader().readLine()).isInstanceOf(IngestPayloadTooLargeException.class);
    }

    @Test
    void aBodyWithinTheLimitReadsInFullThroughTheReader() throws IOException {
        var request = new IngestBodyLimitRequest(bodyOf(100), 100);

        assertThat(request.getReader().readLine()).hasSize(100);
    }
}
