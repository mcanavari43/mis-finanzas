package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OriginValidatorTest {

    @Test
    void isSameOrigin_returnsTrue_whenOriginMatchesSchemeHostAndPort() {
        boolean result = OriginValidator.isSameOrigin("http://192.168.1.10:8080", "http", "192.168.1.10", 8080);

        assertThat(result).isTrue();
    }

    @Test
    void isSameOrigin_returnsFalse_whenOriginHostDiffers() {
        boolean result = OriginValidator.isSameOrigin("http://evil.example.com:8080", "http", "192.168.1.10", 8080);

        assertThat(result).isFalse();
    }

    @Test
    void isSameOrigin_returnsTrue_whenOriginHeaderIsAbsent() {
        boolean result = OriginValidator.isSameOrigin(null, "http", "192.168.1.10", 8080);

        assertThat(result).isTrue();
    }

    @Test
    void isSameOrigin_returnsFalse_whenSchemeDiffersEvenIfHostAndPortMatch() {
        boolean result = OriginValidator.isSameOrigin("https://192.168.1.10:8080", "http", "192.168.1.10", 8080);

        assertThat(result).isFalse();
    }

    @Test
    void isSameOrigin_normalizesDefaultHttpPort_whenOriginOmitsPort() {
        boolean result = OriginValidator.isSameOrigin("http://192.168.1.10", "http", "192.168.1.10", 80);

        assertThat(result).isTrue();
    }

    @Test
    void isSameOrigin_returnsFalse_whenOriginHeaderIsMalformed() {
        boolean result = OriginValidator.isSameOrigin("not-a-valid-origin", "http", "192.168.1.10", 8080);

        assertThat(result).isFalse();
    }
}
