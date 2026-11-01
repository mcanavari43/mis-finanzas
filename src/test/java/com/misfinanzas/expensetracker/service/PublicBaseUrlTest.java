package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublicBaseUrlTest {

    @Test
    void aLinkIsTheBaseUrlThePathAndTheToken() {
        PublicBaseUrl base = PublicBaseUrl.of("https://finanzas.example.org/", true);

        assertThat(base.link("/reset", "abc")).isEqualTo("https://finanzas.example.org/reset?token=abc");
    }

    @Test
    void anAbsoluteUrlIsTheBaseUrlAndThePath() {
        PublicBaseUrl base = PublicBaseUrl.of("https://finanzas.example.org/", true);

        assertThat(base.absolute("/icons/icon-192.png")).isEqualTo("https://finanzas.example.org/icons/icon-192.png");
    }

    @Test
    void theHostIsTheAuthorityOfTheBaseUrl() {
        assertThat(PublicBaseUrl.of("https://finanzas.example.org/", true).host()).isEqualTo("finanzas.example.org");
        assertThat(PublicBaseUrl.of("http://localhost:8080", false).host()).isEqualTo("localhost:8080");
    }

    @Test
    void aMissingBaseUrlNamesTheVariable() {
        assertThatThrownBy(() -> PublicBaseUrl.of(" ", false)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_PUBLIC_BASE_URL");
    }

    @Test
    void plainHttpIsOnlyForLoopbackAndNeverWhenHttpsIsRequired() {
        assertThat(PublicBaseUrl.of("http://localhost:8080", false).link("/reset", "t"))
                .isEqualTo("http://localhost:8080/reset?token=t");
        assertThatThrownBy(() -> PublicBaseUrl.of("http://localhost:8080", true))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("https");
        assertThatThrownBy(() -> PublicBaseUrl.of("http://finanzas.example.org", false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("https");
    }
}
