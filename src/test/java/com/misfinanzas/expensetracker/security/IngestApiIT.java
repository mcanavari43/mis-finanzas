package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The ingest endpoint through the real chain and a real server: what a phone shortcut sees. The parsing and
 * deduplication rules have their own tests; this pins the HTTP contract (statuses, JSON error bodies, the
 * authentication and the throttles) and that a stored expense belongs to the token's owner only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties =
        "spring.datasource.url=jdbc:h2:mem:IngestApiIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class IngestApiIT {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String UNAUTHORIZED =
            "{\"error\":\"unauthorized\",\"message\":\"Missing or invalid token\"}";

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository users;

    @Autowired
    private IngestTokenService tokens;

    @Autowired
    private IngestThrottle throttle;

    @Autowired
    private JdbcTemplate jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    private long ana;
    private long ben;
    private String anaToken;
    private long anaTokenId;
    private String benToken;

    @BeforeEach
    void seed() {
        throttle.clearFailures(LOOPBACK);
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM category_budgets");
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM categories");
        users.deleteAll(); // the tokens go with their owners
        ana = users.save(new User("ana@example.com", "x", UserRole.USER, Instant.now())).getId();
        ben = users.save(new User("ben@example.com", "x", UserRole.USER, Instant.now())).getId();
        IngestTokenService.Created created = tokens.create(ana, "Ana phone", Locale.forLanguageTag("es"),
                ZoneId.of("Europe/Rome"));
        anaToken = created.rawToken();
        anaTokenId = created.id();
        benToken = tokens.create(ben, "Ben phone", Locale.forLanguageTag("es"), ZoneId.of("Europe/Rome")).rawToken();
    }

    private record Reply(int status, String body, String contentType, String retryAfter) {
    }

    private Reply send(String method, String path, String token, String contentType, HttpRequest.BodyPublisher body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, body);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body(),
                response.headers().firstValue("Content-Type").orElse(""),
                response.headers().firstValue("Retry-After").orElse(null));
    }

    private Reply post(String token, String json) throws IOException, InterruptedException {
        return send("POST", "/api/ingest/expenses", token, "application/json", HttpRequest.BodyPublishers.ofString(json));
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("SELECT user_id, amount, currency, source, needs_review FROM transactions");
    }

    @Test
    void anExpenseIsCreatedForTheTokensOwnerAndFlaggedForReview() throws Exception {
        Reply reply = post(anaToken, "{\"amount\":\"12,50\",\"merchant\":\"Cafe\",\"date\":\"2026-11-10\"}");

        assertThat(reply.status()).isEqualTo(201);
        assertThat(reply.contentType()).startsWith("application/json");
        assertThat(reply.body()).contains("\"amount\":12.50", "\"currency\":\"EUR\"", "\"date\":\"2026-11-10\"");
        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.get("user_id")).isEqualTo(ana);
            assertThat(row.get("source")).isEqualTo("INGEST");
            assertThat(row.get("needs_review")).isEqualTo(true);
        });
    }

    @Test
    void theBodyCannotChooseAnotherOwner() throws Exception {
        post(anaToken, "{\"amount\":\"5\",\"merchant\":\"Kiosk\",\"userId\":" + ben + ",\"user_id\":" + ben + "}");

        assertThat(rows()).singleElement().satisfies(row -> assertThat(row.get("user_id")).isEqualTo(ana));
    }

    @Test
    void aRepeatedIdempotencyKeyIs200WithTheSameExpenseAndNoNewRow() throws Exception {
        String json = "{\"amount\":\"12,50\",\"merchant\":\"Cafe\"}";
        HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.ofString(json);
        HttpRequest.Builder first = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ingest/expenses"))
                .header("Authorization", "Bearer " + anaToken).header("Content-Type", "application/json")
                .header("Idempotency-Key", "k-1").POST(body);

        HttpResponse<String> created = http.send(first.build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> repeated = http.send(first.build(), HttpResponse.BodyHandlers.ofString());

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(repeated.body()).isEqualTo(created.body());
        assertThat(rows()).hasSize(1);
    }

    @Test
    void theSameKeyOfAnotherUserIsAnotherExpense() throws Exception {
        for (String token : List.of(anaToken, benToken)) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ingest/expenses"))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .header("Idempotency-Key", "shared")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":\"3\",\"merchant\":\"Kiosk\"}")).build();
            assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(201);
        }

        assertThat(rows()).extracting(row -> row.get("user_id")).containsExactlyInAnyOrder(ana, ben);
    }

    @Test
    void numbersAndTextAreReadAsTheyAreWritten() throws Exception {
        assertThat(post(anaToken, "{\"amount\":12.500,\"merchant\":\"A\"}").body()).contains("\"amount\":12.50");
        assertThat(post(anaToken, "{\"amount\":\"12.500\",\"merchant\":\"B\"}").body()).contains("\"amount\":12500.00");
        assertThat(post(anaToken, "{\"amount\":\"1,234,567.89\",\"merchant\":\"C\"}").status()).isEqualTo(201);
    }

    @Test
    void theTokenSnapshotOfAnArgentineZoneMakesADollarSignPesos() throws Exception {
        String argentine = tokens.create(ben, "AR phone", Locale.forLanguageTag("es"),
                ZoneId.of("America/Argentina/Buenos_Aires")).rawToken();

        assertThat(post(argentine, "{\"amount\":\"$5\",\"merchant\":\"Kiosco\"}").body()).contains("\"currency\":\"ARS\"");
        assertThat(post(anaToken, "{\"amount\":\"$5\",\"merchant\":\"Kiosk\"}").status()).isEqualTo(422);
    }

    @Test
    void everyKindOfAuthenticationFailureIsTheSameJson401() throws Exception {
        tokens.revoke(ben, tokens.all(ben).get(0).getId());
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", ana);
        String body = "{\"amount\":\"5\",\"merchant\":\"Kiosk\"}";

        for (String token : new String[]{null, "A".repeat(43), benToken, anaToken}) {
            Reply reply = post(token, body);

            assertThat(reply.status()).isEqualTo(401);
            assertThat(reply.body()).isEqualTo(UNAUTHORIZED);
            assertThat(reply.contentType()).startsWith("application/json");
        }
        assertThat(rows()).isEmpty();
    }

    @Test
    void anErasedUsersTokenStopsWorkingAndAnotherUsersKeepsWorking() throws Exception {
        jdbc.update("DELETE FROM ingest_token WHERE user_id = ?", ana); // what deleting the account cascades to

        assertThat(post(anaToken, "{\"amount\":\"5\",\"merchant\":\"Kiosk\"}").status()).isEqualTo(401);
        assertThat(post(benToken, "{\"amount\":\"5\",\"merchant\":\"Kiosk\"}").status()).isEqualTo(201);
    }

    @Test
    void theTwentyFirstFailureFromOneAddressIs429ButAValidTokenStillWorks() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(post(null, "{}").status()).isEqualTo(401);
        }

        assertThat(post(null, "{}").status()).isEqualTo(429);
        assertThat(post(anaToken, "{\"amount\":\"5\",\"merchant\":\"Kiosk\"}").status()).isEqualTo(201);
    }

    @Test
    void theSixtyFirstRequestOfATokenInAnHourIs429() throws Exception {
        for (int i = 0; i < 60; i++) {
            throttle.allowToken(anaTokenId);
        }

        Reply reply = post(anaToken, "{\"amount\":\"5\",\"merchant\":\"Kiosk\"}");

        assertThat(reply.status()).isEqualTo(429);
        assertThat(reply.retryAfter()).isEqualTo("3600");
        assertThat(reply.body()).contains("\"error\":\"rate_limited\"");
        throttle.clearToken(anaTokenId);
    }

    @Test
    void malformedRequestsAre400AndUnreadableAmountsAre422() throws Exception {
        assertThat(post(anaToken, "not json").status()).isEqualTo(400);
        assertThat(post(anaToken, "{\"merchant\":\"Kiosk\"}").body()).contains("\"error\":\"malformed_request\"");
        for (String amount : List.of("\"1,234\"", "\"1,234,567\"", "\"$5\"", "\"5 XXX\"", "1e2")) {
            Reply reply = post(anaToken, "{\"amount\":" + amount + ",\"merchant\":\"Kiosk\"}");

            assertThat(reply.status()).as(amount).isEqualTo(422);
            assertThat(reply.contentType()).startsWith("application/json");
        }
        assertThat(rows()).isEmpty();
    }

    @Test
    void theOtherFailuresAreJsonToo() throws Exception {
        Reply notFound = send("POST", "/api/ingest/nope", anaToken, "application/json", HttpRequest.BodyPublishers.ofString("{}"));
        Reply bare = send("POST", "/api/ingest", anaToken, "application/json", HttpRequest.BodyPublishers.ofString("{}"));
        Reply method = send("GET", "/api/ingest/expenses", anaToken, null, HttpRequest.BodyPublishers.noBody());
        Reply type = send("POST", "/api/ingest/expenses", anaToken, "text/plain", HttpRequest.BodyPublishers.ofString("x"));

        assertThat(notFound.status()).isEqualTo(404);
        assertThat(notFound.body()).contains("\"error\":\"not_found\"");
        assertThat(bare.status()).isEqualTo(404);
        assertThat(method.status()).isEqualTo(405);
        assertThat(method.body()).contains("\"error\":\"method_not_allowed\"");
        assertThat(type.status()).isEqualTo(415);
        assertThat(type.body()).contains("\"error\":\"unsupported_media_type\"");
        for (Reply reply : List.of(notFound, bare, method, type)) {
            assertThat(reply.contentType()).startsWith("application/json");
        }
    }

    @Test
    void aBodyOverSixteenKilobytesIs413WhetherOrNotItDeclaresItsLength() throws Exception {
        String big = "{\"amount\":\"5\",\"merchant\":\"" + "m".repeat(17 * 1024) + "\"}";

        Reply declared = post(anaToken, big);
        Reply chunked = send("POST", "/api/ingest/expenses", anaToken, "application/json",
                HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(big.getBytes())));

        assertThat(declared.status()).isEqualTo(413);
        assertThat(chunked.status()).isEqualTo(413);
        assertThat(chunked.body()).contains("\"error\":\"payload_too_large\"");
        assertThat(rows()).isEmpty();
    }
}
