package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * With {@code app.analytics.*} set, both filter chains (pages and static assets) send the policy with the
 * analytics origin added to {@code script-src} and {@code connect-src} only. The disabled policy is pinned by
 * {@link SecurityIT}, which stays unchanged.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.analytics.host=https://analytics.example.org",
        "app.analytics.website-id=123e4567-e89b-12d3-a456-426614174000"})
class AnalyticsEnabledCspIT {

    static final String EXPECTED_ENABLED_CSP = "default-src 'self'; script-src 'self' https://analytics.example.org; "
            + "style-src 'self'; img-src 'self'; font-src 'self'; "
            + "connect-src 'self' https://analytics.example.org; manifest-src 'self'; object-src 'none'; "
            + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @ParameterizedTest
    @ValueSource(strings = {"/", "/login", "/js/app.js"})
    void everyChainSendsThePolicyWithTheAnalyticsOrigin(String path) throws Exception {
        HttpResponse<String> reply = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(reply.headers().allValues("Content-Security-Policy")).containsExactly(EXPECTED_ENABLED_CSP);
    }

    @Test
    void theUnitsExpectedPolicyIsTheOriginalWithTheOriginInserted() {
        assertThat(EXPECTED_ENABLED_CSP).isEqualTo(SecurityIT.EXPECTED_CSP
                .replace("script-src 'self';", "script-src 'self' https://analytics.example.org;")
                .replace("connect-src 'self';", "connect-src 'self' https://analytics.example.org;"));
    }
}
