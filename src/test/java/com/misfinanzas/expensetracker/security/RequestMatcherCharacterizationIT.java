package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins how the production chain's path matchers classify requests, through a real embedded server so the
 * servlet path, the request URI, the firewall and the internal forward of the hidden admin 404 are the real
 * ones. Each row is a request and the exact status (and redirect target) it gets today: which paths are
 * public, which ones hide the admin area behind a 404, and which posts the login throttle counts. The edge
 * cases (trailing slash, extra segment, case, encoded characters, HTTP method) are the places where an
 * Ant-style matcher and a PathPattern one could disagree.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties =
        "spring.datasource.url=jdbc:h2:mem:RequestMatcherCharacterizationIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class RequestMatcherCharacterizationIT {

    private static final String USER_EMAIL = "user@example.com";
    private static final String ADMIN_EMAIL = "admin@example.com";
    private static final String PASSWORD = "correct-horse-battery";
    private static final String LOOPBACK = "127.0.0.1";
    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RateLimiter rateLimiter;

    @Autowired
    private IngestThrottle ingestThrottle;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void seedAccounts() {
        for (String email : List.of(USER_EMAIL, ADMIN_EMAIL)) {
            rateLimiter.clear(LoginThrottleFilter.emailKey(email, LOOPBACK));
        }
        rateLimiter.clear(LoginThrottleFilter.ipKey(LOOPBACK));
        ingestThrottle.clearFailures(LOOPBACK);
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM category_budgets");
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM categories");
        users.deleteAll();
        users.save(new User(USER_EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER, Instant.now()));
        users.save(new User(ADMIN_EMAIL, passwordEncoder.encode(PASSWORD), UserRole.ADMIN, Instant.now()));
    }

    // ---- public paths (anonymous) -------------------------------------------

    @ParameterizedTest(name = "anonymous GET {0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "/login                              | 200",
            "/login/                             | 302 /login",
            "/LOGIN                              | 302 /login",
            "/login/x                            | 302 /login",
            // 404 without an invitation/reset token: answered by the controller, not the login redirect.
            "/register                           | 404",
            "/register/                          | 404",
            "/register/x                         | 404",
            "/REGISTER                           | 302 /login",
            "/reset                              | 404",
            "/reset/x                            | 404",
            "/error                              | 500",
            "/locale                             | 404",
            "/locale/es                          | 405",
            "/locale/es/x                        | 404",
            "/LOCALE/es                          | 302 /login",
            "/css/app.css                        | 200",
            "/css/missing.css                    | 404",
            "/CSS/app.css                        | 302 /login",
            "/js/app.js                          | 200",
            "/js/vendor/chart.umd.js             | 200",
            "/icons/icon.svg                     | 200",
            "/landing/scan-light.webp            | 200",
            "/landing                            | 404",
            "/landing/                           | 404",
            "/LANDING/scan-light.webp            | 302 /login",
            "/manifest.webmanifest               | 200",
            "/manifest.webmanifest/              | 302 /login",
            "/MANIFEST.webmanifest               | 302 /login",
            "/sw.js                              | 302 /login",
            "/service-worker.js                  | 302 /login",
            "/actuator/health                    | 200",
            "/actuator/health/                   | 200",
            "/actuator/health/liveness           | 404",
            "/actuator/healthz                   | 302 /login",
            "/                                   | 200",
            "/privacidad                         | 200",
            "/privacidad/                        | 302 /login",
            "/PRIVACIDAD                         | 302 /login",
            "/dashboard                          | 302 /login",
            "/dashboard/                         | 302 /login",
            "/__not-found__                      | 302 /login",
    })
    void publicPathsForAnAnonymousVisitor(String path, String expected) throws Exception {
        assertThat(describe(get(path, Map.of()))).as("GET " + path).isEqualTo(expected);
    }

    // ---- hidden admin area -------------------------------------------------

    @ParameterizedTest(name = "{0} GET {1} -> {2}")
    @CsvSource(delimiter = '|', value = {
            "anonymous | /admin                 | 404",
            "anonymous | /admin/                | 404",
            "anonymous | /admin/users           | 404",
            "anonymous | /admin/users/          | 404",
            "anonymous | /admin/nope            | 404",
            "anonymous | /admin/users/x/y       | 404",
            "anonymous | /ADMIN                 | 302 /login",
            "anonymous | /Admin/users           | 302 /login",
            "anonymous | /adminx                | 302 /login",
            "anonymous | /administrator         | 302 /login",
            "anonymous | /%61dmin/users         | 404",
            "user      | /admin                 | 404",
            "user      | /admin/                | 404",
            "user      | /admin/users           | 404",
            "user      | /admin/users/          | 404",
            "user      | /admin/nope            | 404",
            "user      | /admin/users/x/y       | 404",
            "user      | /ADMIN                 | 404",
            "user      | /Admin/users           | 404",
            "user      | /adminx                | 404",
            "user      | /%61dmin/users         | 404",
            "user      | /__not-found__         | 404",
            "admin     | /admin                 | 200",
            "admin     | /admin/                | 404",
            "admin     | /admin/users           | 200",
            "admin     | /admin/users/          | 404",
            "admin     | /admin/nope            | 404",
            "admin     | /admin/users/x/y       | 404",
            "admin     | /ADMIN                 | 302 /admin",
            "admin     | /Admin/users           | 302 /admin",
            "admin     | /adminx                | 302 /admin",
            "admin     | /%61dmin/users         | 200",
    })
    void adminPathsAreHiddenFromEveryoneButAnAdmin(String who, String path, String expected) throws Exception {
        assertThat(describe(get(path, sessionOf(who)))).as(who + " GET " + path).isEqualTo(expected);
    }

    /**
     * The hidden 404 is the internal forward to the unmapped path, which only the FORWARD-dispatch matcher lets
     * through: its page is the very page of an unknown path (once the per-session CSRF token is set aside).
     */
    @ParameterizedTest(name = "user GET {0} looks like an unknown path")
    @CsvSource({"/admin", "/admin/users", "/admin/users/x/y"})
    void theHiddenAdmin404IsThePageOfAnUnknownPath(String path) throws Exception {
        Map<String, String> session = sessionOf("user");

        String hidden = get(path, session).body().replaceAll(CSRF_FIELD.pattern(), "");
        String unknown = get("/no-such-page", session).body().replaceAll(CSRF_FIELD.pattern(), "");

        assertThat(hidden).contains("</html>").isEqualTo(unknown);
    }

    /** The access-denied side (a CSRF failure) is routed by the same admin matcher as the entry point. */
    @ParameterizedTest(name = "{0} POST {1} without CSRF -> {2}")
    @CsvSource(delimiter = '|', value = {
            "anonymous | /admin/users/disable   | 404",
            "user      | /admin/users/disable   | 404",
            "admin     | /admin/users/disable   | 403",
            "anonymous | /adminx                | 403",
            "user      | /adminx                | 403",
            "user      | /transactions          | 403",
    })
    void aPostWithoutCsrfIsAnsweredByTheAdminMatcherOnlyUnderAdmin(String who, String path, String expected)
            throws Exception {
        assertThat(describe(post(path, sessionOf(who), Map.of("id", "1")))).as(who + " POST " + path)
                .isEqualTo(expected);
    }

    // ---- login throttle ----------------------------------------------------

    /**
     * With the user's email over its limit, only a POST to exactly /login is stopped by the throttle (it goes to
     * the locked notice); every other method or path reaches whatever would answer it without the throttle.
     */
    @ParameterizedTest(name = "blocked {0} {1} -> {2}")
    @CsvSource(delimiter = '|', value = {
            "POST | /login          | 302 /login?locked",
            "POST | /login?x=1      | 302 /login?locked",
            // The firewall rejects a lower-case method before any matcher sees it.
            "post | /login          | 400",
            "POST | /login/         | 302 /login",
            "POST | /LOGIN          | 302 /login",
            "POST | /login/x        | 302 /login",
            "PUT  | /login          | 405",
            "GET  | /login          | 200",
            "HEAD | /login          | 200",
            "OPTIONS | /login       | 200",
            // StrictHttpFirewall is what keeps path tricks away from the matcher: rejected before any filter.
            "POST | /login;x=y      | 400",
            "POST | //login         | 400",
            "POST | /%2e/login      | 400",
            "POST | /%2f/login      | 400",
            "POST | /%2F/login      | 400",
            // An encoded unreserved letter is decoded before matching: still the login path, still throttled.
            "POST | /%6cogin        | 302 /login?locked",
    })
    void theThrottleCountsOnlyAPostToExactlyTheLoginPath(String method, String path, String expected)
            throws Exception {
        for (int i = 0; i < LoginThrottleFilter.EMAIL_IP_LIMIT; i++) {
            rateLimiter.record(LoginThrottleFilter.emailKey(USER_EMAIL, LOOPBACK), LoginThrottleFilter.WINDOW);
        }
        Reply page = get("/login", Map.of());
        Map<String, String> jar = new LinkedHashMap<>(page.cookies());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("email", USER_EMAIL);
        form.put("password", PASSWORD);
        form.put("_csrf", page.csrf());

        Reply reply = "GET".equals(method) ? get(path, jar) : send(method, path, jar, form);

        assertThat(describe(reply)).as("blocked " + method + " " + path).isEqualTo(expected);
    }

    // ---- ingest API ------------------------------------------------------------

    /**
     * {@code /api/ingest/**} has its own stateless chain: a request without a valid bearer token is a 401 (never the
     * login redirect), whoever else it claims to be. The matcher is case-sensitive and exact on the prefix, so other
     * spellings fall to the app chain.
     */
    @ParameterizedTest(name = "{0} {1} {2} -> {3}")
    @CsvSource(delimiter = '|', value = {
            "anonymous | GET  | /api/ingest/expenses | 401",
            "anonymous | GET  | /api/ingest          | 401",
            "anonymous | GET  | /api/ingest/nope     | 401",
            "user      | GET  | /api/ingest/expenses | 401",
            "admin     | GET  | /api/ingest/expenses | 401",
            "anonymous | POST | /api/ingest/expenses | 401",
            "user      | POST | /api/ingest/expenses | 401",
            "anonymous | GET  | /API/INGEST/expenses | 302 /login",
            "anonymous | GET  | /api/ingestx         | 302 /login",
            "anonymous | GET  | /api                 | 302 /login",
    })
    void theIngestChainAnswersWithoutATokenWithA401(String who, String method, String path, String expected)
            throws Exception {
        Reply reply = "GET".equals(method) ? get(path, sessionOf(who)) : post(path, sessionOf(who), Map.of("a", "b"));

        assertThat(describe(reply)).as(who + " " + method + " " + path).isEqualTo(expected);
    }

    // ---- tiny HTTP helpers -------------------------------------------------

    private record Reply(int status, String location, String body, List<String> setCookies) {
        Map<String, String> cookies() {
            Map<String, String> jar = new LinkedHashMap<>();
            for (String header : setCookies) {
                int semicolon = header.indexOf(';');
                String pair = semicolon < 0 ? header : header.substring(0, semicolon);
                int eq = pair.indexOf('=');
                jar.put(pair.substring(0, eq), pair.substring(eq + 1));
            }
            return jar;
        }

        String csrf() {
            Matcher matcher = CSRF_FIELD.matcher(body);
            assertThat(matcher.find()).as("a _csrf hidden field in the page").isTrue();
            return matcher.group(1);
        }
    }

    /** "status" or "status location", the location without scheme and host. */
    private String describe(Reply reply) {
        if (reply.location() == null) {
            return String.valueOf(reply.status());
        }
        String location = reply.location().replaceFirst("^https?://[^/]+", "");
        return reply.status() + " " + location;
    }

    private Map<String, String> sessionOf(String who) throws IOException, InterruptedException {
        return switch (who) {
            case "anonymous" -> Map.of();
            case "user" -> login(USER_EMAIL);
            case "admin" -> login(ADMIN_EMAIL);
            default -> throw new IllegalArgumentException(who);
        };
    }

    private Map<String, String> login(String email) throws IOException, InterruptedException {
        Reply page = get("/login", Map.of());
        Map<String, String> jar = new LinkedHashMap<>(page.cookies());
        Reply reply = send("POST", "/login", jar, Map.of("email", email, "password", PASSWORD, "_csrf", page.csrf()));
        assertThat(reply.location()).as("signed in as " + email)
                .endsWith(ADMIN_EMAIL.equals(email) ? "/admin" : "/dashboard");
        jar.putAll(reply.cookies());
        return jar;
    }

    private Reply get(String path, Map<String, String> cookies) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(uri(path)).GET(), cookies);
    }

    private Reply post(String path, Map<String, String> cookies, Map<String, String> form)
            throws IOException, InterruptedException {
        return send("POST", path, cookies, form);
    }

    private Reply send(String method, String path, Map<String, String> cookies, Map<String, String> form)
            throws IOException, InterruptedException {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .method(method, HttpRequest.BodyPublishers.ofString(body)), cookies);
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private Reply send(HttpRequest.Builder request, Map<String, String> cookies)
            throws IOException, InterruptedException {
        if (!cookies.isEmpty()) {
            request.header("Cookie", cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining("; ")));
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.headers().firstValue("Location").orElse(null),
                response.body(), response.headers().allValues("Set-Cookie"));
    }
}
