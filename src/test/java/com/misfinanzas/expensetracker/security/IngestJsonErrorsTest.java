package com.misfinanzas.expensetracker.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class IngestJsonErrorsTest {

    @Test
    void aMessageWithQuoteBackslashAndControlCharactersStillParsesAndRoundTrips() throws Exception {
        String message = "bad \"amount\" in C:\tmp\nline two\ttab \u0001";
        MockHttpServletResponse response = new MockHttpServletResponse();

        IngestJsonErrors.write(response, 400, "malformed_request", message);

        JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
        assertThat(body.get("error").asText()).isEqualTo("malformed_request");
        assertThat(body.get("message").asText()).isEqualTo(message);
        assertThat(response.getContentAsString()).doesNotContain("\n");
    }

    @Test
    void aCodeIsEscapedToo() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        IngestJsonErrors.write(response, 400, "a\"b", "m");

        assertThat(new ObjectMapper().readTree(response.getContentAsString()).get("error").asText())
                .isEqualTo("a\"b");
    }

    @Test
    void fixedMessagesKeepTheirExactShape() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        IngestJsonErrors.write(response, 500, IngestJsonErrors.INTERNAL_ERROR, "Unexpected error");

        assertThat(response.getContentAsString())
                .isEqualTo("{\"error\":\"internal_error\",\"message\":\"Unexpected error\"}");
    }
}
