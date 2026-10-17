package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A cold start of the installed PWA sends the page and its static assets in parallel, all with the same
 * remember-me cookie and no session. If every one of those requests redeemed (and so rotated) the same persistent
 * token, Spring Security would read the later ones as cookie theft, answer 500 and delete every token of the user.
 * These tests pin that only the page redeems the cookie, and that the user keeps "keep me signed in".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RememberMeConcurrencyIT {

    private static final String EMAIL = "ana@example.com";
    private static final String PASSWORD = "correct-horse-battery";
    private static final String LOOPBACK = "127.0.0.1";
    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    // Only failed sign-ins count towards LoginThrottleFilter's limits (a success clears them), and this class
    // signs in at most ROUNDS times with the right password, so the throttle cannot interfere.
    private static final int ROUNDS = 5;

    private static final String PAGE = "/dashboard";

    /** What a PWA fetches on a cold start besides the page: public assets, each of which must simply be served. */
    private static final List<String> ASSETS = List.of("/css/app.css", "/js/app.js", "/js/early.js",
            "/manifest.webmanifest", "/icons/icon-192.png", "/icons/apple-touch-icon.png");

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

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void seedAccount() {
        wipe();
        users.save(new User(EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER, Instant.now()));
    }

    /** Also after the test: the account must not leak into the other ITs that share this context's database. */
    @AfterEach
    void cleanUp() {
        http.close();
        wipe();
    }

    private void wipe() {
        rateLimiter.clear(LoginThrottleFilter.emailKey(EMAIL, LOOPBACK));
        rateLimiter.clear(LoginThrottleFilter.ipKey(LOOPBACK));
        jdbc.update("DELETE FROM persistent_logins");
        // Signing in gives an account without categories the default ones, so they go before their owners.
        jdbc.update("DELETE FROM category_budgets");
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM categories");
        users.deleteAll();
    }

    // ---- tiny HTTP helpers -------------------------------------------------

    private record Reply(String path, int status, String location, List<String> setCookies,
                         java.net.http.HttpHeaders headers) {
        /** The remember-me values this reply tells the browser to store (empty values clear the cookie). */
        List<String> rememberMeValues() {
            return setCookies.stream().filter(c -> c.startsWith("remember-me="))
                    .map(c -> c.substring("remember-me=".length(), c.indexOf(';') < 0 ? c.length() : c.indexOf(';')))
                    .toList();
        }

        String summary() {
            return path + "=" + status;
        }
    }

    private Reply get(String path, String rememberMe, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(TIMEOUT).GET();
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        if (rememberMe != null) {
            request.header("Cookie", "remember-me=" + rememberMe);
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(path, response.statusCode(), response.headers().firstValue("Location").orElse(null),
                response.headers().allValues("Set-Cookie"), response.headers());
    }

    /** Signs in with "keep me signed in" ticked and returns the remember-me cookie value the browser would store. */
    private String loginWithRememberMe() throws Exception {
        HttpResponse<String> page = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/login"))
                .timeout(TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString());
        String session = page.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("JSESSIONID="))
                .map(c -> c.substring(0, c.indexOf(';'))).findFirst().orElseThrow();
        Matcher csrf = CSRF_FIELD.matcher(page.body());
        assertThat(csrf.find()).isTrue();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("email", EMAIL);
        form.put("password", PASSWORD);
        form.put("_csrf", csrf.group(1));
        form.put("remember-me", "on");
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpResponse<String> reply = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/login"))
                .timeout(TIMEOUT).header("Content-Type", "application/x-www-form-urlencoded").header("Cookie", session)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(reply.statusCode()).isEqualTo(302);
        return reply.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("remember-me="))
                .map(c -> c.substring("remember-me=".length(), c.indexOf(';'))).findFirst().orElseThrow();
    }

    /** All requests leave at the same instant, as a browser's parallel cold-start fetches do. */
    private List<Reply> burst(List<String> paths, String rememberMe) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(paths.size());
        try {
            CountDownLatch ready = new CountDownLatch(paths.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Reply> replies = Collections.synchronizedList(new ArrayList<>());
            List<Future<?>> pending = new ArrayList<>();
            for (String path : paths) {
                pending.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    replies.add(get(path, rememberMe));
                    return null;
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<String> failed = new ArrayList<>();
            for (int i = 0; i < pending.size(); i++) {
                try {
                    pending.get(i).get(TIMEOUT.toSeconds() + 10, TimeUnit.SECONDS);
                } catch (ExecutionException | TimeoutException e) {
                    failed.add(paths.get(i) + ": " + e);
                }
            }
            assertThat(failed).as("requests of the burst that did not complete").isEmpty();
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    private List<Map<String, Object>> tokenRows() {
        return jdbc.queryForList("SELECT series, token FROM persistent_logins WHERE username = ?", EMAIL);
    }

    private static String describe(List<Reply> replies) {
        return replies.stream().map(Reply::summary).collect(Collectors.joining(", "));
    }

    // ---- the cold start ----------------------------------------------------

    @Test
    void aColdStartBurstWithTheSameRememberMeCookieNeverFailsAndKeepsTheUserSignedIn() throws Exception {
        List<String> paths = new ArrayList<>(ASSETS);
        paths.add(PAGE);
        List<String> problems = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            jdbc.update("DELETE FROM persistent_logins");
            String cookie = loginWithRememberMe();

            List<Reply> replies = burst(paths, cookie);

            String summary = "round " + round + " [" + describe(replies) + "]";
            for (Reply reply : replies) {
                if (reply.status() != 200) {
                    problems.add(summary + ": " + reply.path() + " answered " + reply.status() + " instead of 200");
                }
            }
            // Only the page redeems the cookie, so it is rotated exactly once and the browser holds that one.
            List<String> stored = replies.stream().flatMap(r -> r.rememberMeValues().stream()).toList();
            if (stored.size() != 1 || stored.get(0).isEmpty()) {
                problems.add(summary + ": expected exactly one new remember-me cookie, got " + stored);
                continue;
            }
            if (tokenRows().size() != 1) {
                problems.add(summary + ": expected the user's one persistent token, found " + tokenRows().size());
            }
            Reply followUp = get(PAGE, stored.get(0));
            if (followUp.status() != 200) {
                problems.add(summary + ": follow-up " + PAGE + " with the cookie the browser holds gave "
                        + followUp.status() + " instead of 200");
            }
        }

        assertThat(problems).as("rounds that broke the cold start or the remember-me token").isEmpty();
    }

    /** Two tabs restoring, a double tap: several pages redeem the same cookie at once and must all be served. */
    @Test
    void severalPagesRedeemingTheSameCookieAtOnceAreAllServedAndConvergeOnOneToken() throws Exception {
        List<String> pages = List.of("/dashboard", "/transactions", "/settings", "/dashboard", "/transactions",
                "/settings");
        List<String> problems = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            jdbc.update("DELETE FROM persistent_logins");
            String cookie = loginWithRememberMe();

            List<Reply> replies = burst(pages, cookie);

            String summary = "round " + round + " [" + describe(replies) + "]";
            for (Reply reply : replies) {
                if (reply.status() != 200) {
                    problems.add(summary + ": " + reply.path() + " answered " + reply.status() + " instead of 200");
                }
            }
            List<String> stored = replies.stream().flatMap(r -> r.rememberMeValues().stream()).toList();
            if (stored.size() != 1 || stored.get(0).isEmpty()) {
                problems.add(summary + ": expected exactly one remember-me Set-Cookie (the rotating request), got " + stored);
                continue;
            }
            if (tokenRows().size() != 1) {
                problems.add(summary + ": expected the user's one persistent token, found " + tokenRows().size());
            }
            Reply followUp = get(PAGE, stored.get(0));
            if (followUp.status() != 200) {
                problems.add(summary + ": follow-up with the one cookie the browser received gave " + followUp.status());
            }
        }

        assertThat(problems).as("rounds in which parallel page redemptions broke remember-me").isEmpty();
    }

    /**
     * After a deploy the PWA still holds cached HTML that points at old content-hashed asset names. Those 404s are
     * error-dispatched to /error, which belongs to the app chain: they must not redeem the cookie either.
     */
    @Test
    void aBurstOfStaleAssetNotFoundsNeitherFailsNorTouchesTheRememberMeToken() throws Exception {
        List<String> paths = List.of("/css/nope-1.css", "/css/nope-2.css", "/js/nope-3.js", "/js/nope-4.js",
                "/landing/nope-5.png", "/icons/nope-6.png");
        List<String> problems = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            jdbc.update("DELETE FROM persistent_logins");
            String cookie = loginWithRememberMe();
            List<Map<String, Object>> before = tokenRows();

            List<Reply> replies = burst(paths, cookie);

            String summary = "round " + round + " [" + describe(replies) + "]";
            for (Reply reply : replies) {
                if (reply.status() != 404) {
                    problems.add(summary + ": " + reply.path() + " answered " + reply.status() + " instead of 404");
                }
                if (!reply.rememberMeValues().isEmpty()) {
                    problems.add(summary + ": " + reply.path() + " sent a remember-me Set-Cookie");
                }
            }
            if (!tokenRows().equals(before)) {
                problems.add(summary + ": the persistent token changed or was removed, was " + before + " now "
                        + tokenRows());
            }
        }

        assertThat(problems).as("rounds in which stale asset 404s hit the remember-me token").isEmpty();
    }

    @Test
    void theSameRequestsOneAfterAnotherWorkAndKeepTheUserSignedIn() throws Exception {
        String held = loginWithRememberMe();
        List<String> paths = new ArrayList<>(ASSETS);
        paths.add(PAGE);
        for (String path : paths) {
            Reply reply = get(path, held);
            assertThat(reply.status()).as(path).isEqualTo(200);
            if (!reply.rememberMeValues().isEmpty()) {
                held = reply.rememberMeValues().get(0);
            }
        }

        assertThat(tokenRows()).hasSize(1);
        assertThat(get(PAGE, held).status()).isEqualTo(200);
    }

    // ---- what the static chain promises ----------------------------------------

    @Test
    void aStaticRequestWithTheCookieLeavesThePersistentTokenAndTheCookieJarUntouched() throws Exception {
        String cookie = loginWithRememberMe();
        List<Map<String, Object>> before = tokenRows();

        for (String path : ASSETS) {
            Reply reply = get(path, cookie, "X-Forwarded-Proto", "https");

            assertThat(reply.status()).as(path).isEqualTo(200);
            assertThat(reply.setCookies()).as(path + " Set-Cookie (no session, no remember-me)").isEmpty();
            assertThat(reply.headers().allValues("Strict-Transport-Security")).as(path)
                    .containsExactly("max-age=31536000");
            assertThat(reply.headers().allValues("Content-Security-Policy")).as(path)
                    .containsExactly(SecurityIT.EXPECTED_CSP);
            assertThat(reply.headers().allValues("X-Content-Type-Options")).as(path).containsExactly("nosniff");
        }
        assertThat(tokenRows()).isEqualTo(before);
    }

    @Test
    void aDifferentlyCasedStaticPathIsNotAStaticPathAndFallsToTheAppChain() throws Exception {
        Reply reply = get("/CSS/app.css", null);

        assertThat(reply.status()).isEqualTo(302);
        assertThat(reply.location()).endsWith("/login");
    }
}
