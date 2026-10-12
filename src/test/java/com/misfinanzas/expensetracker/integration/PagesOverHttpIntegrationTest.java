package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.net.CookieManager;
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
 * Pages of a signed-in user with data, served by the real embedded server (MockMvc never commits a response
 * early, so it cannot catch a page that fails after its first buffer of HTML was sent).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:PagesOverHttpIntegrationTest;DB_CLOSE_DELAY=-1",
        // Plain-http test client: a Secure session cookie would never come back.
        "server.servlet.session.cookie.secure=false"})
@Import(PinnedClockConfig.class)
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PagesOverHttpIntegrationTest {

    private static final String EMAIL = "pages-over-http@example.com";
    private static final String PASSWORD = "a-long-test-password-1";

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository users;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

    @BeforeAll
    void signInAUserWithHistory() throws Exception {
        long userId = users.saveAndFlush(new User(EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER,
                Instant.parse("2026-01-01T10:00:00Z"))).getId();
        Category food = categories.save(new Category(userId, "Restaurantes", "restaurantes"));
        for (int month = 4; month <= 10; month++) {
            transactions.save(new Transaction(userId, TransactionType.EXPENSE,
                    new BigDecimal(month == 10 ? "400.00" : "50.00"), "EUR",
                    PinnedClockConfig.TODAY.withMonth(month).withDayOfMonth(2), "Cena " + month, food));
        }

        String login = get("/login").body();
        Matcher csrf = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(login);
        assertThat(csrf.find()).isTrue();
        String form = "email=" + URLEncoder.encode(EMAIL, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8)
                + "&_csrf=" + URLEncoder.encode(csrf.group(1), StandardCharsets.UTF_8);
        HttpResponse<String> signedIn = client.send(HttpRequest.newBuilder(uri("/login"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(signedIn.headers().firstValue("Location")).as("status %s", signedIn.statusCode())
                .get().asString().endsWith("/dashboard");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/dashboard", "/transactions", "/insights", "/customize", "/settings"})
    void aSignedInUserWithDataGetsTheWholePage(String path) throws Exception {
        HttpResponse<String> response = get(path);

        assertThat(response.statusCode()).as(path).isEqualTo(200);
        assertThat(response.body().stripTrailing()).as(path).endsWith("</html>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/dashboard", "/transactions", "/insights", "/customize", "/settings"})
    void aSignedInPageHasExactlyOneLanguageSwitch(String path) throws Exception {
        String body = get(path).body();

        assertThat(body.split("class=\"locale-switch\"", -1)).as(path).hasSize(2);
    }

    @Test
    void theDashboardShowsTheInsightsSummaryWithItsToneSelector() throws Exception {
        assertThat(get("/dashboard").body()).contains("class=\"insight-summary-line\"", "class=\"tone-switch\"");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
