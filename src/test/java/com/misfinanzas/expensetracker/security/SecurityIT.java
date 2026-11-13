package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The production security chain end to end against a real embedded server
 * (random port), so session and remember-me cookie attributes, forwarded
 * headers and redirects are the real ones. A raw HTTP client keeps the
 * cookies by hand because the server marks them Secure while the test talks
 * plain HTTP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecurityIT {

    private static final String EMAIL = "ana@example.com";
    private static final String DISABLED_EMAIL = "off@example.com";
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
    private SessionRevoker sessionRevoker;

    @Autowired
    private com.misfinanzas.expensetracker.service.IngestTokenService ingestTokens;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void seedAccounts() {
        for (String email : List.of(EMAIL, DISABLED_EMAIL, "nobody@example.com")) {
            rateLimiter.clear(LoginThrottleFilter.emailKey(email, LOOPBACK));
        }
        rateLimiter.clear(LoginThrottleFilter.ipKey(LOOPBACK));
        jdbc.update("DELETE FROM persistent_logins");
        // Signing in gives an account without categories the default ones, so they go before their owners.
        jdbc.update("DELETE FROM category_budgets");
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM categories");
        users.deleteAll();
        users.save(new User(EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER, Instant.now()));
        users.save(new User(DISABLED_EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER, Instant.now()));
        jdbc.update("UPDATE users SET enabled = FALSE WHERE email = ?", DISABLED_EMAIL);
    }

    // ---- tiny HTTP helpers -------------------------------------------------

    private record Reply(int status, String location, String body, List<String> setCookies,
                         java.net.http.HttpHeaders headers) {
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

    private record LoginResult(Reply reply, Map<String, String> jar) {
    }

    private Reply get(String path, Map<String, String> cookies, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        return send(request, cookies, headers);
    }

    private Reply post(String path, Map<String, String> cookies, Map<String, String> form)
            throws IOException, InterruptedException {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        return send(request, cookies);
    }

    private Reply send(HttpRequest.Builder request, Map<String, String> cookies, String... headers)
            throws IOException, InterruptedException {
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        if (!cookies.isEmpty()) {
            request.header("Cookie", cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining("; ")));
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.headers().firstValue("Location").orElse(null),
                response.body(), new ArrayList<>(response.headers().allValues("Set-Cookie")), response.headers());
    }

    /** Opens /login, then submits the form; returns the login reply and the cookie jar to reuse. */
    private LoginResult login(String email, String password, boolean rememberMe)
            throws IOException, InterruptedException {
        return login(email, password, rememberMe, Map.of());
    }

    /** As {@link #login(String, String, boolean)}, sending {@code extraCookies} (e.g. the language) too. */
    private LoginResult login(String email, String password, boolean rememberMe, Map<String, String> extraCookies)
            throws IOException, InterruptedException {
        Reply page = get("/login", extraCookies);
        Map<String, String> jar = new LinkedHashMap<>(extraCookies);
        jar.putAll(page.cookies());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("email", email);
        form.put("password", password);
        form.put("_csrf", page.csrf());
        if (rememberMe) {
            form.put("remember-me", "on");
        }
        Reply reply = post("/login", jar, form);
        jar.putAll(reply.cookies());
        return new LoginResult(reply, jar);
    }

    // ---- scenarios ---------------------------------------------------------

    @Test
    void anonymousRequestsToProtectedPagesRedirectToLogin() throws Exception {
        for (String path : List.of("/dashboard", "/transactions", "/settings")) {
            Reply reply = get(path, Map.of());

            assertThat(reply.status()).as(path).isEqualTo(302);
            assertThat(reply.location()).as(path).endsWith("/login");
        }
    }

    @Test
    void theBareDomainIsAPublicLandingPageForAnonymousVisitors() throws Exception {
        Reply reply = get("/", Map.of());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body()).contains("class=\"badge-beta\"");
    }

    @Test
    void loginPageIsPublicAndCarriesACsrfField() throws Exception {
        Reply page = get("/login", Map.of());

        assertThat(page.status()).isEqualTo(200);
        assertThat(page.body()).contains("name=\"email\"").contains("name=\"password\"");
        assertThat(page.csrf()).isNotBlank();
    }

    @Test
    void validCredentialsStartASessionAndLandOnTheDashboard() throws Exception {
        LoginResult result = login(EMAIL, PASSWORD, false);

        assertThat(result.reply().status()).isEqualTo(302);
        assertThat(result.reply().location()).endsWith("/dashboard");
        assertThat(get("/dashboard", result.jar()).status()).isEqualTo(200);
    }

    @Test
    void everyLoginFailureIsTheSameGenericRedirect() throws Exception {
        Reply wrongPassword = login(EMAIL, "not-the-password!", false).reply();
        Reply unknownEmail = login("nobody@example.com", PASSWORD, false).reply();
        Reply disabledAccount = login(DISABLED_EMAIL, PASSWORD, false).reply();

        for (Reply failure : List.of(wrongPassword, unknownEmail, disabledAccount)) {
            assertThat(failure.status()).isEqualTo(302);
            assertThat(failure.location()).endsWith("/login?error");
        }
        Reply errorPage = get("/login?error", Map.of());
        assertThat(errorPage.status()).isEqualTo(200);
        assertThat(errorPage.body()).doesNotContain(EMAIL).doesNotContain(DISABLED_EMAIL);
    }

    @Test
    void aFailedSignInKeepsTheTypedEmailForTheNextPageViewOnlyAndNeverInTheUrl() throws Exception {
        LoginResult failed = login(EMAIL, "not-the-password!", false);

        assertThat(failed.reply().location()).doesNotContain("ana");
        Reply first = get("/login?error", failed.jar());
        Reply second = get("/login", failed.jar());
        assertThat(first.body()).contains("value=\"" + EMAIL + "\"");
        assertThat(second.body()).doesNotContain(EMAIL);
        assertThat(get("/login?error", Map.of()).body()).doesNotContain(EMAIL);
    }

    @Test
    void theSessionIdChangesOnSuccessEvenWhenAFailedAttemptCreatedOne() throws Exception {
        LoginResult failed = login(EMAIL, "not-the-password!", false);
        String before = failed.jar().get("JSESSIONID");
        Reply page = get("/login?error", failed.jar());

        Reply success = post("/login", failed.jar(), Map.of("email", EMAIL, "password", PASSWORD, "_csrf", page.csrf()));

        assertThat(success.location()).endsWith("/dashboard");
        if (before != null) {
            assertThat(success.cookies().get("JSESSIONID")).isNotNull().isNotEqualTo(before);
        }
    }

    @Test
    void theLockedPageShowsTheDistinctPausedNoticeAndNotTheWrongPasswordOne() throws Exception {
        Reply lockedPage = get("/login?locked", Map.of());

        assertThat(lockedPage.status()).isEqualTo(200);
        assertThat(lockedPage.body()).contains("15").contains("role=\"alert\"")
                .doesNotContain("Correo o contraseña incorrectos");
    }

    @Test
    void aLoginPostWithoutACsrfTokenIsForbidden() throws Exception {
        Reply page = get("/login", Map.of());

        Reply reply = post("/login", page.cookies(), Map.of("email", EMAIL, "password", PASSWORD));

        assertThat(reply.status()).isEqualTo(403);
    }

    @Test
    void anAuthenticatedWriteWithoutACsrfTokenIsForbiddenAndWithOneIsNot() throws Exception {
        LoginResult result = login(EMAIL, PASSWORD, false);

        Reply withoutToken = post("/transactions/999/delete", result.jar(), Map.of());
        assertThat(withoutToken.status()).isEqualTo(403);

        String token = get("/transactions", result.jar()).csrf();
        Reply withToken = post("/transactions/999/delete", result.jar(), Map.of("_csrf", token));
        assertThat(withToken.status()).isEqualTo(404); // passed CSRF, reached the controller: no such transaction
    }

    @Test
    void sessionAndRememberMeCookiesAreSecureHttpOnlyAndSameSiteLax() throws Exception {
        Reply page = get("/login", Map.of());
        LoginResult result = login(EMAIL, PASSWORD, true);

        List<String> cookies = new ArrayList<>(page.setCookies());
        cookies.addAll(result.reply().setCookies());
        assertThat(cookies).anyMatch(c -> c.startsWith("JSESSIONID="));
        assertThat(cookies).anyMatch(c -> c.startsWith("remember-me="));
        for (String cookie : cookies) {
            assertThat(cookie.toLowerCase(Locale.ROOT)).as(cookie).contains("secure").contains("httponly")
                    .contains("samesite=lax");
        }
    }

    @Test
    void rememberMePersistsATokenInTheDatabase() throws Exception {
        login(EMAIL, PASSWORD, true);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins WHERE username = ?", Integer.class,
                EMAIL)).isEqualTo(1);
    }

    @Test
    void withoutRememberMeNoTokenIsStored() throws Exception {
        login(EMAIL, PASSWORD, false);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins", Integer.class)).isZero();
    }

    @Test
    void logoutIsAPostWithCsrfAndEndsTheSession() throws Exception {
        LoginResult result = login(EMAIL, PASSWORD, false);
        String token = get("/transactions", result.jar()).csrf();

        assertThat(post("/logout", result.jar(), Map.of()).status()).isEqualTo(403);
        Reply logout = post("/logout", result.jar(), Map.of("_csrf", token));

        assertThat(logout.status()).isEqualTo(302);
        assertThat(logout.location()).endsWith("/login?logout");
        Map<String, String> afterLogout = new LinkedHashMap<>(result.jar());
        afterLogout.putAll(logout.cookies());
        assertThat(get("/dashboard", afterLogout).status()).isEqualTo(302);
    }

    @Test
    void forwardedHeadersFromTheProxyDriveRedirects() throws Exception {
        Reply reply = get("/dashboard", Map.of(), "X-Forwarded-Proto", "https", "X-Forwarded-Host",
                "finanzas.example.org");

        assertThat(reply.status()).isEqualTo(302);
        assertThat(reply.location()).isEqualTo("https://finanzas.example.org/login");
    }

    /** nginx adds none of these any more: the app is their single owner (deploy/nginx/check.sh). */
    static final String EXPECTED_CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; "
            + "font-src 'self'; connect-src 'self'; manifest-src 'self'; object-src 'none'; base-uri 'self'; "
            + "form-action 'self'; frame-ancestors 'none'";

    @ParameterizedTest
    @ValueSource(strings = {"/", "/login", "/privacidad", "/css/app.css", "/js/app.js", "/manifest.webmanifest",
            "/icons/icon.svg"})
    void pagesAndStaticAssetsCarryEachSecurityHeaderExactlyOnce(String path) throws Exception {
        java.net.http.HttpHeaders headers = get(path, Map.of(), "X-Forwarded-Proto", "https").headers();

        assertThat(headers.allValues("Strict-Transport-Security")).containsExactly("max-age=31536000");
        assertThat(headers.allValues("X-Content-Type-Options")).containsExactly("nosniff");
        assertThat(headers.allValues("X-Frame-Options")).containsExactly("DENY");
        assertThat(headers.allValues("Referrer-Policy")).containsExactly("same-origin");
        assertThat(headers.allValues("Content-Security-Policy")).containsExactly(EXPECTED_CSP);
    }

    @Test
    void hstsIsOnlySentOnRequestsTheProxyMarkedAsHttps() throws Exception {
        java.net.http.HttpHeaders plain = get("/login", Map.of()).headers();

        assertThat(plain.allValues("Strict-Transport-Security")).isEmpty();
        assertThat(plain.allValues("X-Content-Type-Options")).containsExactly("nosniff");
        assertThat(plain.allValues("Content-Security-Policy")).containsExactly(EXPECTED_CSP);
    }

    @Test
    void staticAssetsAndHealthStayPublic() throws Exception {
        assertThat(get("/manifest.webmanifest", Map.of()).status()).isEqualTo(200);
        assertThat(get("/icons/icon.svg", Map.of()).status()).isEqualTo(200);
        assertThat(get("/actuator/health", Map.of()).status()).isEqualTo(200);
    }

    // ---- throttling ---------------------------------------------------------

    private void failLogins(String email, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            // the failure that reaches the limit already shows the paused notice
            assertThat(login(email, "wrong-password-" + i, false).reply().location())
                    .endsWith(i == LoginThrottleFilter.EMAIL_IP_LIMIT - 1 ? "/login?locked" : "/login?error");
        }
    }

    @Test
    void theSixthAttemptWithTheCorrectPasswordIsRejectedAfterFiveFailures() throws Exception {
        failLogins(EMAIL, 5);

        Reply blocked = login(EMAIL, PASSWORD, false).reply();

        assertThat(blocked.status()).isEqualTo(302);
        assertThat(blocked.location()).endsWith("/login?locked");
        assertThat(blocked.setCookies()).noneMatch(c -> c.startsWith("remember-me="));
    }

    @Test
    void fourFailuresDoNotBlockTheCorrectPassword() throws Exception {
        failLogins(EMAIL, 4);

        Reply reply = login(EMAIL, PASSWORD, false).reply();

        assertThat(reply.location()).endsWith("/dashboard");
    }

    @Test
    void aSuccessfulLoginClearsTheEmailAndIpCounter() throws Exception {
        failLogins(EMAIL, 4);
        assertThat(login(EMAIL, PASSWORD, false).reply().location()).endsWith("/dashboard");

        failLogins(EMAIL, 4); // would be the 5th..8th failure had the counter not been cleared

        assertThat(login(EMAIL, PASSWORD, false).reply().location()).endsWith("/dashboard");
    }

    @Test
    void blockingOneEmailLeavesOtherAccountsFromTheSameAddressAlone() throws Exception {
        failLogins("nobody@example.com", 5);

        assertThat(login("nobody@example.com", PASSWORD, false).reply().location()).endsWith("/login?locked");
        assertThat(login(EMAIL, PASSWORD, false).reply().location()).endsWith("/dashboard");
    }

    @Test
    void fiftyFailuresFromOneAddressBlockEveryAccountOnIt() throws Exception {
        for (int i = 0; i < 50; i++) {
            assertThat(login("probe" + i + "@example.com", "wrong-password", false).reply().location())
                    .endsWith(i == LoginThrottleFilter.IP_LIMIT - 1 ? "/login?locked" : "/login?error");
        }

        Reply blocked = login(EMAIL, PASSWORD, false).reply();

        assertThat(blocked.location()).endsWith("/login?locked");
    }

    @Test
    void forty9FailuresFromOneAddressStillAllowARealLogin() throws Exception {
        for (int i = 0; i < 49; i++) {
            login("probe" + i + "@example.com", "wrong-password", false);
        }

        assertThat(login(EMAIL, PASSWORD, false).reply().location()).endsWith("/dashboard");
    }

    @Test
    void aFloodOfAttackerKeysNeverLocksOutALegitimateUser() throws Exception {
        for (int i = 0; i < 12_000; i++) {
            rateLimiter.record(LoginThrottleFilter.emailKey("attacker" + i + "@example.com", "203.0.113." + (i % 250)),
                    LoginThrottleFilter.WINDOW);
        }

        assertThat(login(EMAIL, PASSWORD, false).reply().location()).endsWith("/dashboard");
    }

    @Test
    void failuresAreCountedAgainstTheClientAddressTheTrustedProxyForwards() throws Exception {
        // The test connects from loopback, a trusted proxy address, so X-Forwarded-For is honoured.
        String client = "198.51.100.7";
        rateLimiter.clear(LoginThrottleFilter.ipKey(client));
        Reply page = get("/login", Map.of());
        Map<String, String> form = Map.of("email", EMAIL, "password", "wrong-password", "_csrf", page.csrf());
        String body = form.entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));

        Reply failed = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/login"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body)),
                page.cookies(), "X-Forwarded-For", client);

        assertThat(failed.location()).endsWith("/login?error");
        assertThat(rateLimiter.isBlocked(LoginThrottleFilter.ipKey(client), 1, LoginThrottleFilter.WINDOW)).isTrue();
        assertThat(rateLimiter.isBlocked(LoginThrottleFilter.ipKey(LOOPBACK), 1, LoginThrottleFilter.WINDOW)).isFalse();
        rateLimiter.clear(LoginThrottleFilter.ipKey(client));
        rateLimiter.clear(LoginThrottleFilter.emailKey(EMAIL, client));
    }

    @Test
    void anIngestTokenAuthenticatesNothingOutsideTheIngestApi() throws Exception {
        long userId = users.findByEmail(EMAIL).orElseThrow().getId();
        String raw = ingestTokens.create(userId, "phone", java.util.Locale.forLanguageTag("es"),
                java.time.ZoneId.of("Europe/Rome")).rawToken();

        Reply page = get("/dashboard", Map.of(), "Authorization", "Bearer " + raw);

        assertThat(page.status()).isEqualTo(302);
        assertThat(page.location()).endsWith("/login");
    }

    @Test
    void aSuccessfulLoginRecordsWhenItHappened() throws Exception {
        assertThat(users.findByEmail(EMAIL).orElseThrow().getLastLoginAt()).isNull();

        login(EMAIL, PASSWORD, false);

        assertThat(users.findByEmail(EMAIL).orElseThrow().getLastLoginAt()).isNotNull();
        assertThat(users.findByEmail(DISABLED_EMAIL).orElseThrow().getLastLoginAt()).isNull();
    }

    @Test
    void aFailedLoginLeavesLastLoginUntouched() throws Exception {
        login(EMAIL, "wrong-password-1", false);

        assertThat(users.findByEmail(EMAIL).orElseThrow().getLastLoginAt()).isNull();
    }

    // ---- remember-me and revocation ------------------------------------------

    private static Map<String, String> rememberMeOnly(LoginResult login) {
        String cookie = login.jar().get("remember-me");
        assertThat(cookie).as("a remember-me cookie after logging in with the box ticked").isNotBlank();
        return Map.of("remember-me", cookie);
    }

    @Test
    void rememberMeKeepsTheUserInAfterTheSessionIsGone() throws Exception {
        LoginResult login = login(EMAIL, PASSWORD, true);

        Reply withoutSession = get("/dashboard", rememberMeOnly(login));

        assertThat(withoutSession.status()).isEqualTo(200);
    }

    @Test
    void withoutTheCookieOrTheSessionTheUserIsAnonymous() throws Exception {
        login(EMAIL, PASSWORD, true);

        assertThat(get("/dashboard", Map.of()).status()).isEqualTo(302);
    }

    @Test
    void aDisabledAccountCannotComeBackWithItsRememberMeCookie() throws Exception {
        LoginResult login = login(EMAIL, PASSWORD, true);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE email = ?", EMAIL);

        Reply reply = get("/dashboard", rememberMeOnly(login));

        assertThat(reply.status()).isEqualTo(302);
        assertThat(reply.location()).endsWith("/login");
    }

    @Test
    void revokingADisabledUserKillsItsLiveSessionAndItsRememberMeToken() throws Exception {
        LoginResult login = login(EMAIL, PASSWORD, true);
        assertThat(get("/dashboard", login.jar()).status()).isEqualTo(200);
        long userId = users.findByEmail(EMAIL).orElseThrow().getId();

        jdbc.update("UPDATE users SET enabled = FALSE WHERE email = ?", EMAIL);
        sessionRevoker.revokeAll(userId, EMAIL, null);

        Reply liveSession = get("/dashboard", login.jar());
        assertThat(liveSession.status()).isEqualTo(302);
        assertThat(liveSession.location()).endsWith("/login");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins WHERE username = ?", Integer.class,
                EMAIL)).isZero();
        assertThat(get("/dashboard", rememberMeOnly(login)).status()).isEqualTo(302);
    }

    @Test
    void revokingOneUserLeavesAnotherUsersSessionAlone() throws Exception {
        LoginResult ana = login(EMAIL, PASSWORD, true);
        users.save(new User("ben@example.com", passwordEncoder.encode(PASSWORD), UserRole.USER, Instant.now()));
        LoginResult ben = login("ben@example.com", PASSWORD, false);

        sessionRevoker.revokeAll(users.findByEmail(EMAIL).orElseThrow().getId(), EMAIL, null);

        assertThat(get("/dashboard", ana.jar()).status()).isEqualTo(302);
        assertThat(get("/dashboard", ben.jar()).status()).isEqualTo(200);
    }

    // ---- default categories on sign-in ------------------------------------------------------

    private List<String> categoryNamesOf(String email) {
        return jdbc.queryForList("SELECT c.display_name FROM categories c JOIN users u ON u.id = c.user_id"
                + " WHERE u.email = ? ORDER BY c.display_name", String.class, email);
    }

    @Test
    void signingInGivesAnAccountWithoutCategoriesTheDefaultsInTheBrowsersLanguage() throws Exception {
        LoginResult login = login(EMAIL, PASSWORD, false, Map.of("lang", "it"));

        assertThat(login.reply().location()).endsWith("/dashboard");
        assertThat(categoryNamesOf(EMAIL)).hasSize(12).contains("Spesa", "Altro").doesNotContain("Supermercado");
    }

    @Test
    void signingInLeavesAnAccountThatHasCategoriesAlone() throws Exception {
        long userId = users.findByEmail(EMAIL).orElseThrow().getId();
        jdbc.update("INSERT INTO categories (user_id, display_name, normalized_key, color_slot) VALUES (?, ?, ?, ?)",
                userId, "Mascotas", "mascotas", 3);

        login(EMAIL, PASSWORD, false);

        assertThat(categoryNamesOf(EMAIL)).containsExactly("Mascotas");
    }

    @Test
    void comingBackWithTheRememberMeCookieAlsoSeedsAnAccountWithoutCategories() throws Exception {
        LoginResult login = login(EMAIL, PASSWORD, true);
        jdbc.update("DELETE FROM categories");
        Map<String, String> cookies = new LinkedHashMap<>(rememberMeOnly(login));
        cookies.put("lang", "it");

        Reply reply = get("/dashboard", cookies);

        assertThat(reply.status()).isEqualTo(200);
        assertThat(categoryNamesOf(EMAIL)).hasSize(12).contains("Spesa");
    }
}
