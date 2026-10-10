package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class LanguageCookieLocaleResolverTest {

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final Locale IT = Locale.forLanguageTag("it");

    private final LanguageCookieLocaleResolver resolver = new LanguageCookieLocaleResolver();

    private static MockHttpServletRequest request(String acceptLanguage, String cookie) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (acceptLanguage != null) {
            request.addHeader("Accept-Language", acceptLanguage);
        }
        if (cookie != null) {
            request.setCookies(new Cookie(LanguageCookieLocaleResolver.COOKIE_NAME, cookie));
        }
        return request;
    }

    @Test
    void withoutAnAcceptLanguageHeaderTheAppStartsInSpanish() {
        assertThat(resolver.resolveLocale(new MockHttpServletRequest())).isEqualTo(ES);
    }

    @ParameterizedTest(name = "Accept-Language \"{0}\" -> {1}")
    @CsvSource(delimiter = '|', value = {
            "it|it", "it-IT|it", "it-CH,de;q=0.8|it", "fr, it;q=0.8|it", "en-US,en;q=0.9,it;q=0.5|it",
            "es|es", "es-AR|es", "es-ES,it;q=0.9|es", "it;q=0.5, es;q=0.9|es", "en-US|es", "de, fr|es", "*|es"})
    void theFirstSupportedLanguageInTheBrowsersOrderWins(String acceptLanguage, String expected) {
        assertThat(resolver.resolveLocale(request(acceptLanguage, null))).isEqualTo(Locale.forLanguageTag(expected));
    }

    @Test
    void aMalformedHeaderFallsBackToSpanish() {
        assertThat(resolver.resolveLocale(request("it;q=nope;;", null))).isEqualTo(ES);
    }

    @Test
    void theRememberedChoiceWinsOverTheBrowser() {
        assertThat(resolver.resolveLocale(request("es-ES", "it"))).isEqualTo(IT);
        assertThat(resolver.resolveLocale(request("it-IT", "es"))).isEqualTo(ES);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fr", "", "it-IT", "IT", "es;x", "<script>"})
    void aCookieValueOtherThanEsOrItIsIgnored(String value) {
        assertThat(resolver.resolveLocale(request("it-IT", value))).isEqualTo(IT);
        assertThat(resolver.resolveLocale(request(null, value))).isEqualTo(ES);
    }

    @Test
    void choosingALanguageRemembersItForAYearInAnHttpOnlyLaxCookie() {
        MockHttpServletRequest request = request("es", null);
        MockHttpServletResponse response = new MockHttpServletResponse();

        resolver.setLocale(request, response, Locale.forLanguageTag("it-IT"));

        assertThat(response.getHeader("Set-Cookie"))
                .startsWith("lang=it;")
                .contains("Path=/", "Max-Age=31536000", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Secure");
        // The rest of this request is already in the new language.
        assertThat(resolver.resolveLocale(request)).isEqualTo(IT);
    }

    @Test
    void theCookieIsSecureOnSecureRequests() {
        MockHttpServletRequest request = request(null, null);
        request.setSecure(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        resolver.setLocale(request, response, ES);

        assertThat(response.getHeader("Set-Cookie")).startsWith("lang=es;").contains("Secure");
    }

    @Test
    void anUnsupportedChoiceForgetsTheCookieAndFollowsTheBrowserAgain() {
        MockHttpServletRequest request = request("it-IT", "es");
        MockHttpServletResponse response = new MockHttpServletResponse();

        resolver.setLocale(request, response, Locale.FRENCH);

        assertThat(response.getHeader("Set-Cookie")).startsWith("lang=;").contains("Max-Age=0");
        assertThat(resolver.resolveLocale(request)).isEqualTo(IT);
    }
}
