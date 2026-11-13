package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnalyticsSettingsTest {

    private static final String ID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String HOST = "https://analytics.example.org";

    @Test
    void blankHostAndBlankIdAreDisabled() {
        assertThat(AnalyticsSettings.of("", "", "finanzas.example.org").enabled()).isFalse();
        assertThat(AnalyticsSettings.of(null, "  ", "finanzas.example.org").enabled()).isFalse();
        assertThat(AnalyticsSettings.disabled().enabled()).isFalse();
        assertThat(AnalyticsSettings.disabled().tag()).isSameAs(AnalyticsTag.OFF);
    }

    @Test
    void exactlyOneValueSetFailsFast() {
        assertThatThrownBy(() -> AnalyticsSettings.of(HOST, "", "finanzas.example.org"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("APP_ANALYTICS");
        assertThatThrownBy(() -> AnalyticsSettings.of("", ID, "finanzas.example.org"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("APP_ANALYTICS");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://analytics.example.org",
            "https://analytics.example.org/path",
            "https://analytics.example.org?x=1",
            "https://analytics.example.org/#frag",
            "https://*.example.org",
            "https://analytics.example.org;",
            "https://analytics example.org",
            "https://analytics.example.org'",
            "https://user:pw@analytics.example.org",
            "https://Analytics.Example.org",
            "analytics.example.org",
            "https://analytics.example.org:abc"})
    void anInvalidHostFailsFastWithoutEchoingIt(String host) {
        assertThatThrownBy(() -> AnalyticsSettings.of(host, ID, "finanzas.example.org"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.analytics.host")
                .hasMessageNotContaining(host);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "123e4567-e89b-12d3-a456-42661417400", "123e4567-e89b-12d3-a456-426614174000;",
            "123e4567-e89b-12d3-a456-426614174000\""})
    void aNonUuidWebsiteIdFailsFast(String id) {
        assertThatThrownBy(() -> AnalyticsSettings.of(HOST, id, "finanzas.example.org"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.analytics.website-id");
    }

    @Test
    void anOptionalPortIsAccepted() {
        AnalyticsSettings settings = AnalyticsSettings.of("https://analytics.example.org:8443", ID, "f.example.org");

        assertThat(settings.origin()).isEqualTo("https://analytics.example.org:8443");
    }

    @Test
    void aTrailingSlashIsNormalizedToAnOrigin() {
        AnalyticsSettings settings = AnalyticsSettings.of(HOST + "/", ID, "finanzas.example.org");

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.origin()).isEqualTo(HOST);
    }

    @Test
    void theTagCarriesTheScriptUrlTheIdAndTheDomainWithoutPort() {
        AnalyticsTag tag = AnalyticsSettings.of(HOST, ID, "finanzas.example.org:8443").tag();

        assertThat(tag.enabled()).isTrue();
        assertThat(tag.scriptUrl()).isEqualTo(HOST + "/script.js");
        assertThat(tag.websiteId()).isEqualTo(ID);
        assertThat(tag.domains()).isEqualTo("finanzas.example.org");
    }

    @Test
    void theOffTagIsDisabled() {
        assertThat(AnalyticsTag.OFF.enabled()).isFalse();
    }
}
