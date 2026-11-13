package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.LoginThrottleFilter;
import com.misfinanzas.expensetracker.security.RateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * The admin panel against a real embedded server and real logins (sessions, remember-me cookies,
 * the session registry), which MockMvc cannot exercise: an admin disables a signed-in user and that
 * user's session and remember-me token die; an admin invites someone who then registers and signs in;
 * a normal user and an anonymous visitor are told the panel does not exist.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:AdminAccountLifecycleIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.public-base-url=https://finanzas.example.org"})
class AdminAccountLifecycleIT {

    private static final String ADMIN = "boss@example.com";
    private static final String ANA = "ana@example.com";
    private static final String PASSWORD = "correct-horse-battery";
    private static final String LOOPBACK = "127.0.0.1";
    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");
    private static final Pattern INVITATION = Pattern.compile("/register\\?token=([A-Za-z0-9_-]{43})");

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

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void seed() {
        for (String email : List.of(ADMIN, ANA, "new@example.com")) {
            rateLimiter.clear(LoginThrottleFilter.emailKey(email, LOOPBACK));
        }
        rateLimiter.clear(LoginThrottleFilter.ipKey(LOOPBACK));
        rateLimiter.clear("register:" + LOOPBACK);
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM categories"); // accounts registered here get default categories
        jdbc.update("DELETE FROM users");
        users.save(new User(ADMIN, passwordEncoder.encode(PASSWORD), UserRole.ADMIN, Instant.now()));
        users.save(new User(ANA, passwordEncoder.encode(PASSWORD), UserRole.USER, Instant.now()));
    }

    private record Reply(int status, String location, String body, List<String> setCookies,
                         Map<String, List<String>> headers) {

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

    private Reply get(String path, Map<String, String> cookies) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET(), cookies);
    }

    private Reply post(String path, Map<String, String> cookies, Map<String, String> form)
            throws IOException, InterruptedException {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)), cookies);
    }

    private Reply send(HttpRequest.Builder request, Map<String, String> cookies)
            throws IOException, InterruptedException {
        if (!cookies.isEmpty()) {
            request.header("Cookie", cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining("; ")));
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.headers().firstValue("Location").orElse(null),
                response.body(), response.headers().allValues("Set-Cookie"), response.headers().map());
    }

    private Map<String, String> login(String email, boolean rememberMe) throws IOException, InterruptedException {
        Reply page = get("/login", Map.of());
        Map<String, String> jar = new LinkedHashMap<>(page.cookies());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("email", email);
        form.put("password", PASSWORD);
        form.put("_csrf", page.csrf());
        if (rememberMe) {
            form.put("remember-me", "on");
        }
        Reply reply = post("/login", jar, form);
        assertThat(reply.location()).as("login of %s", email).endsWith(ADMIN.equals(email) ? "/admin" : "/dashboard");
        jar.putAll(reply.cookies());
        return jar;
    }

    private long idOf(String email) {
        return users.findByEmail(email).orElseThrow().getId();
    }

    @Test
    void anonymousVisitorsAndNormalUsersAreToldThePanelDoesNotExist() throws Exception {
        Map<String, String> ana = login(ANA, false);

        Reply anon = get("/admin/users", Map.of()); assertThat(anon.status()).as("loc=" + anon.location()).isEqualTo(404);
        assertThat(get("/admin/users", ana).status()).isEqualTo(404);
        assertThat(get("/admin/invitations", ana).status()).isEqualTo(404);
        assertThat(get("/dashboard", ana).body()).doesNotContain("/admin");
    }

    @Test
    void anAdminReachesThePanelAndSeesTheNavLink() throws Exception {
        Map<String, String> boss = login(ADMIN, false);

        Reply users = get("/admin/users", boss);

        assertThat(users.status()).isEqualTo(200);
        assertThat(users.body()).contains(ANA, ADMIN);
        assertThat(users.body()).contains("href=\"/admin\"");
        Reply finance = get("/dashboard", boss); // an admin account never sees the finance app
        assertThat(finance.status()).isEqualTo(302);
        assertThat(finance.location()).endsWith("/admin");
    }

    @Test
    void disablingASignedInUserKillsItsSessionAndItsRememberMeToken() throws Exception {
        Map<String, String> boss = login(ADMIN, false);
        Map<String, String> ana = login(ANA, true);
        Map<String, String> rememberMeOnly = Map.of("remember-me", ana.get("remember-me"));
        assertThat(get("/dashboard", ana).status()).isEqualTo(200);
        assertThat(get("/dashboard", rememberMeOnly).status()).isEqualTo(200);

        Reply disabled = post("/admin/users/disable", boss, Map.of("id", String.valueOf(idOf(ANA)),
                "_csrf", get("/admin/users", boss).csrf()));

        assertThat(disabled.status()).isEqualTo(302);
        assertThat(disabled.location()).endsWith("/admin/users?selected=" + idOf(ANA));
        Reply liveSession = get("/dashboard", ana);
        assertThat(liveSession.status()).isEqualTo(302);
        assertThat(liveSession.location()).endsWith("/login");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins WHERE username = ?", Integer.class,
                ANA)).isZero();
        Reply cookieOnly = get("/dashboard", rememberMeOnly);
        assertThat(cookieOnly.status()).isEqualTo(302);
        assertThat(cookieOnly.location()).endsWith("/login");
        assertThat(get("/admin/users", boss).status()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT action FROM account_audit", String.class)).containsExactly("USER_DISABLED");
    }

    private static final java.util.Set<String> VOLATILE_HEADERS = java.util.Set.of("date", "content-length",
            "set-cookie", "connection", "keep-alive", "transfer-encoding");

    private static Map<String, List<String>> comparableHeaders(Reply reply) {
        Map<String, List<String>> kept = new java.util.TreeMap<>();
        reply.headers().forEach((name, values) -> {
            if (!VOLATILE_HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                kept.put(name.toLowerCase(java.util.Locale.ROOT), values);
            }
        });
        return kept;
    }

    /** The page with everything that legitimately varies per request removed: CSRF tokens and the requested path. */
    private static String comparableBody(Reply reply, String requestedPath) {
        return reply.body()
                .replaceAll("name=\"_csrf\"\\s+value=\"[^\"]*\"", "name=\"_csrf\" value=\"X\"")
                .replace(requestedPath, "/REQUESTED")
                .replace(java.net.URLEncoder.encode(requestedPath, StandardCharsets.UTF_8), "/REQUESTED");
    }

    @Test
    void forASignedInNormalUserTheAdminAreaLooksExactlyLikeAnyUnknownPage() throws Exception {
        Map<String, String> ana = login(ANA, false);
        String unknown = "/definitely-not-a-route";
        Reply missing = get(unknown, ana);
        assertThat(missing.status()).isEqualTo(404);

        for (String admin : List.of("/admin", "/admin/users", "/admin/invitations", "/admin/activity")) {
            Reply hidden = get(admin, ana);

            assertThat(hidden.status()).as(admin).isEqualTo(missing.status());
            assertThat(comparableHeaders(hidden)).as("headers of %s", admin).isEqualTo(comparableHeaders(missing));
            assertThat(comparableBody(hidden, admin)).as("body of %s", admin)
                    .isEqualTo(comparableBody(missing, unknown));
        }
    }

    @Test
    void inEveryToneTheAdminAreaStillLooksExactlyLikeAnyUnknownPage() throws Exception {
        Map<String, String> ana = login(ANA, false);
        String unknown = "/definitely-not-a-route";
        Map<String, String> lines = Map.of(
                "passive", "No pasa nada, a todos se nos pierde algo. Hasta una página.",
                "normal", "Esta página no figura en tus movimientos. Ni en los de nadie.",
                "angry", "¿Otra vez gastando clics en páginas que no existen? Te invito a volver al panel.");

        for (Map.Entry<String, String> tone : lines.entrySet()) {
            users.updateTone(idOf(ANA), tone.getKey());
            Reply missing = get(unknown, ana);
            Reply hidden = get("/admin/users", ana);

            assertThat(missing.body()).as(tone.getKey()).contains(tone.getValue());
            assertThat(comparableBody(hidden, "/admin/users")).as(tone.getKey())
                    .isEqualTo(comparableBody(missing, unknown));
        }
    }

    @Test
    void forAnAnonymousVisitorTheAdminAreaLooksExactlyLikeAnUnknownPublicPage() throws Exception {
        // Unknown paths outside the public area send a visitor to the login; an unknown public one is a 404.
        String unknown = "/landing/definitely-not-a-file";
        Map<String, String> angry = Map.of("tone", "angry");
        Reply missing = get(unknown, angry);
        assertThat(missing.status()).isEqualTo(404);

        Reply hidden = get("/admin/users", angry);

        assertThat(hidden.status()).isEqualTo(missing.status());
        assertThat(comparableBody(hidden, "/admin/users")).isEqualTo(comparableBody(missing, unknown));
    }

    @Test
    void thePostsToTheAdminAreaAlsoLookLikeAnyUnknownPostForANormalUser() throws Exception {
        Map<String, String> ana = login(ANA, false);
        String csrf = get("/dashboard", ana).csrf();
        String unknown = "/definitely-not-a-route";
        Reply missing = post(unknown, ana, Map.of("_csrf", csrf));

        for (String admin : List.of("/admin/users/disable", "/admin/invitations")) {
            Reply hidden = post(admin, ana, Map.of("_csrf", csrf, "id", "1"));

            assertThat(hidden.status()).as(admin).isEqualTo(missing.status());
            assertThat(comparableHeaders(hidden)).as("headers of %s", admin).isEqualTo(comparableHeaders(missing));
            assertThat(comparableBody(hidden, admin)).as("body of %s", admin)
                    .isEqualTo(comparableBody(missing, unknown));
        }
    }

    @Test
    void theInternalNotFoundPathIsNotReachableOnItsOwn() throws Exception {
        Reply direct = get("/__not-found__", Map.of());

        assertThat(direct.status()).isEqualTo(302);
        assertThat(direct.location()).endsWith("/login");
    }

    @Test
    void anInvitedPersonRegistersThroughTheIssuedLinkAndSignsIn() throws Exception {
        Map<String, String> boss = login(ADMIN, false);

        Reply created = post("/admin/invitations", boss, Map.of("label", "for Nueva",
                "_csrf", get("/admin/invitations", boss).csrf()));
        assertThat(created.status()).isEqualTo(200);
        Matcher link = INVITATION.matcher(created.body());
        assertThat(link.find()).isTrue();
        String token = link.group(1);

        Reply form = get("/register?token=" + token, Map.of());
        assertThat(form.status()).isEqualTo(200);
        Map<String, String> jar = new LinkedHashMap<>(form.cookies());
        Reply registered = post("/register", jar, Map.of("token", token, "email", "new@example.com",
                "password", PASSWORD, "confirmPassword", PASSWORD, "_csrf", form.csrf()));
        assertThat(registered.status()).isEqualTo(302);
        assertThat(registered.location()).endsWith("/login?registered");

        assertThat(login("new@example.com", false)).isNotEmpty();
        assertThat(get("/admin/invitations", boss).body()).doesNotContain(token).doesNotContain("for Nueva");
        assertThat(get("/register?token=" + token, Map.of()).status()).isEqualTo(404);
    }
}
