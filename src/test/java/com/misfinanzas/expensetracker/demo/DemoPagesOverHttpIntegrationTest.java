package com.misfinanzas.expensetracker.demo;

import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Demo pages served by the real embedded server. MockMvc never commits a response early, so it cannot catch a
 * page whose rendering needs a new session (the CSRF token of a form) after the first buffer of HTML was already
 * sent: the visitor gets a 200 whose body is cut off. The demo signs every visitor in without a session, so
 * these requests carry no cookie, like a first visit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties =
        "spring.datasource.url=jdbc:h2:mem:DemoPagesOverHttpIntegrationTest;DB_CLOSE_DELAY=-1")
@ActiveProfiles("demo")
@Import(PinnedClockConfig.class)
@DirtiesContext
class DemoPagesOverHttpIntegrationTest {

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @ParameterizedTest
    @ValueSource(strings = {"/dashboard", "/transactions", "/insights", "/customize", "/transactions/new?type=EXPENSE"})
    void aFirstVisitGetsTheWholePage(String path) throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body().stripTrailing()).as(path).endsWith("</html>");
    }

    @Test
    void theDashboardShowsTheInsightsSummaryWithItsToneSelector() throws Exception {
        String body = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/dashboard")).build(),
                HttpResponse.BodyHandlers.ofString()).body();

        assertThat(body).contains("class=\"insight-summary-line\"", "class=\"tone-switch\"");
    }

    @Test
    void anUnknownPageSpeaksInTheToneCookieAndKeepsTheSignedInChrome() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/no-such-page"))
                        .header("Accept", "text/html").header("Cookie", "tone=passive").build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body().replaceAll(";jsessionid=[0-9A-F]+", "")).contains(
                "No pasa nada, a todos se nos pierde algo. Hasta una página.", "<nav class=\"tabbar\"",
                "href=\"/dashboard\">Volver al panel</a>");
        assertThat(response.body().stripTrailing()).endsWith("</html>");
    }
}
