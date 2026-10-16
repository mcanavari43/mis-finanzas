package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ViewerZoneResolverTest {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");

    private final ViewerZoneResolver resolver = new ViewerZoneResolver(ROME);

    private static MockHttpServletRequest withTz(String value) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("tz", value));
        return request;
    }

    @Test
    void aValidCookieWins() {
        assertThat(resolver.resolve(withTz("America/Argentina/Buenos_Aires")))
                .isEqualTo(ZoneId.of("America/Argentina/Buenos_Aires"));
        assertThat(resolver.resolve(withTz("Asia/Tokyo"))).isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(resolver.resolve(withTz("UTC"))).isEqualTo(ZoneId.of("UTC"));
    }

    @Test
    void noCookiesAtAllFallsBackToTheDefault() {
        assertThat(resolver.resolve(new MockHttpServletRequest())).isEqualTo(ROME);
    }

    @Test
    void otherCookiesAreIgnored() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("lang", "it"), new Cookie("timezone", "Asia/Tokyo"));

        assertThat(resolver.resolve(request)).isEqualTo(ROME);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "Mars/Phobos", "../../etc/passwd", "Europe/Rome; Path=/", "<script>", "europe/nowhere",
            "GMT+99", "%00"})
    void anInvalidCookieFallsBackToTheDefaultInsteadOfFailing(String value) {
        assertThat(resolver.resolve(withTz(value))).isEqualTo(ROME);
    }

    @Test
    void anOverlongCookieIsNotEvenParsed() {
        assertThat(resolver.resolve(withTz("Europe/" + "a".repeat(500)))).isEqualTo(ROME);
    }

    @Test
    void theDefaultIsConfigurable() {
        ViewerZoneResolver tokyo = ViewerZoneResolver.withDefault("Asia/Tokyo");

        assertThat(tokyo.resolve(new MockHttpServletRequest())).isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(tokyo.resolve(withTz("nonsense"))).isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(tokyo.resolve(withTz("Europe/Madrid"))).isEqualTo(ZoneId.of("Europe/Madrid"));
    }

    @Test
    void aMisconfiguredDefaultFailsAtStartupNamingTheProperty() {
        assertThatThrownBy(() -> ViewerZoneResolver.withDefault("Nowhere/Land"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("app.default-zone");
        assertThatThrownBy(() -> ViewerZoneResolver.withDefault("")).isInstanceOf(IllegalStateException.class);
    }
}
