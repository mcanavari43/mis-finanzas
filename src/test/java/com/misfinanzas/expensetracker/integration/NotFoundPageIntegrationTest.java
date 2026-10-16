package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The 404 page against the real embedded server: a title, one line in the visitor's tone (the stored tone of a
 * signed-in user, the tone cookie of an anonymous visitor), an empty-wallet drawing and one way back, to the
 * dashboard when signed in and to the landing page otherwise. Other errors keep their serious copy.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:NotFoundPageIntegrationTest;DB_CLOSE_DELAY=-1"})
@Import(NotFoundPageIntegrationTest.FailingController.class)
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NotFoundPageIntegrationTest {

    private static final String EMAIL = "not-found@example.com";
    private static final String PASSWORD = "a-long-test-password-1";
    private static final String PASSIVE = "No pasa nada, a todos se nos pierde algo. Hasta una página.";
    private static final String NORMAL = "Esta página no figura en tus movimientos. Ni en los de nadie.";
    private static final String ANGRY =
            "¿Otra vez gastando clics en páginas que no existen? Te invito a volver al panel.";

    /** A page that always fails, to see the 500 page. */
    @RestController
    static class FailingController {
        @GetMapping("/test-only/fails")
        String fails() {
            throw new IllegalStateException("boom");
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    private long userId;
    private String session;

    @BeforeAll
    void signIn() throws Exception {
        userId = users.saveAndFlush(new User(EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER,
                Instant.parse("2026-01-01T10:00:00Z"))).getId();
        HttpResponse<String> login = get("/login", "");
        Matcher csrf = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(login.body());
        assertThat(csrf.find()).isTrue();
        String anonymousSession = sessionCookie(login);
        String form = "email=" + URLEncoder.encode(EMAIL, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8)
                + "&_csrf=" + URLEncoder.encode(csrf.group(1), StandardCharsets.UTF_8);
        HttpResponse<String> signedIn = http.send(HttpRequest.newBuilder(uri("/login"))
                        .header("Cookie", anonymousSession)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(signedIn.headers().firstValue("Location")).get().asString().endsWith("/dashboard");
        session = sessionCookie(signedIn);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "passive | No pasa nada, a todos se nos pierde algo. Hasta una página.",
            "normal  | Esta página no figura en tus movimientos. Ni en los de nadie.",
            "angry   | ¿Otra vez gastando clics en páginas que no existen? Te invito a volver al panel."})
    void aSignedInUserGetsTheLineOfTheirToneAndAWayBackToTheDashboard(String tone, String line) throws Exception {
        users.updateTone(userId, tone);

        HttpResponse<String> response = get("/no-such-page", session);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("Página no encontrada", line, "class=\"error-wallet\"",
                "href=\"/dashboard\">Volver al panel</a>");
        assertThat(response.body()).doesNotContain("href=\"/\"", "El recurso solicitado no existe.");
        assertThat(response.body().stripTrailing()).endsWith("</html>");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "tone=passive | No pasa nada, a todos se nos pierde algo. Hasta una página.",
            "tone=angry   | ¿Otra vez gastando clics en páginas que no existen? Te invito a volver al panel.",
            "''           | Esta página no figura en tus movimientos. Ni en los de nadie."})
    void anAnonymousVisitorGetsTheLineOfTheToneCookieAndAWayToTheLandingPage(String cookie, String line)
            throws Exception {
        HttpResponse<String> response = get("/admin", cookie);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(withoutSessionId(response)).contains("Página no encontrada", line, "href=\"/\">Ir al inicio</a>");
        assertThat(withoutSessionId(response)).doesNotContain("href=\"/dashboard\"");
    }

    @Test
    void anAnonymousVisitorOnAPublicPathGetsNoTabBarAndALogoPointingHome() throws Exception {
        HttpResponse<String> response = get("/landing/nope", "");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(withoutSessionId(response)).contains("Página no encontrada", NORMAL, "href=\"/\">Ir al inicio</a>",
                "<a class=\"brand\" href=\"/\">", "class=\"locale-switch\"");
        assertThat(withoutSessionId(response)).doesNotContain("class=\"tabbar\"", "href=\"/dashboard\"", "href=\"/transactions\"",
                "topbar-actions");
    }

    @Test
    void aSignedInUserStillGetsTheTabBarAndTheAccountActionsOnTheNotFoundPage() throws Exception {
        String body = get("/no-such-page", session).body();

        assertThat(body).contains("<nav class=\"tabbar\"", "href=\"/transactions\"", "topbar-actions",
                "<a class=\"brand\" href=\"/dashboard\">");
    }

    @Test
    void theItalianPageSpeaksItalianInEveryTone() throws Exception {
        String[][] expected = {
                {"passive", "Niente di grave, a tutti capita di perdere qualcosa. Perfino una pagina."},
                {"normal", "Questa pagina non risulta tra i tuoi movimenti. Né tra quelli di nessun altro."},
                {"angry", "Ancora clic spesi su pagine che non esistono? Ti invito a tornare alla bacheca."}};
        for (String[] tone : expected) {
            users.updateTone(userId, tone[0]);

            String body = get("/no-such-page", session + "; lang=it").body();

            assertThat(body).as(tone[0]).contains("Pagina non trovata", tone[1],
                    "href=\"/dashboard\">Torna alla bacheca</a>");
        }
        assertThat(withoutSessionId(get("/admin", "lang=it"))).contains("href=\"/\">Vai alla pagina iniziale</a>");
    }

    @Test
    void aServerErrorKeepsItsSeriousCopy() throws Exception {
        users.updateTone(userId, "angry");

        HttpResponse<String> response = get("/test-only/fails", session);

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).contains("<h1>Error</h1>", "Se produjo un error inesperado.",
                "href=\"/dashboard\">Volver al panel</a>");
        assertThat(response.body()).doesNotContain("Página no encontrada", "error-wallet", PASSIVE, NORMAL, ANGRY);
    }

    private HttpResponse<String> get(String path, String cookies) throws Exception {
        // As a browser asks: otherwise the error controller answers a server error in JSON.
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).header("Accept", "text/html").GET();
        if (!cookies.isBlank()) {
            request.header("Cookie", cookies);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * The page of a first-time anonymous visitor, whose links still carry the new session id (there is no session
     * cookie to rely on yet), without it.
     */
    private static String withoutSessionId(HttpResponse<String> response) {
        return response.body().replaceAll(";jsessionid=[0-9A-F]+", "");
    }

    private static String sessionCookie(HttpResponse<String> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(header -> header.startsWith("JSESSIONID="))
                .map(header -> header.substring(0, header.indexOf(';')))
                .findFirst().orElseThrow();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
