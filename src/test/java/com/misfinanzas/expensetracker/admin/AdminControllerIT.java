package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin panel through the real security chain and database: only an administrator reaches it
 * (everyone else, anonymous included, gets 404), every POST needs a CSRF token, links come from the
 * configured base URL and are shown exactly once, and no raw token reaches a log, a redirect or a
 * page that is shown later. Not transactional: the services commit and roll back for real.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:AdminControllerIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.public-base-url=https://finanzas.example.org",
        "logging.level.com.misfinanzas=TRACE",
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=DEBUG",
        "logging.level.org.hibernate.SQL=DEBUG",
        "logging.level.org.hibernate.orm.jdbc.bind=TRACE"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class AdminControllerIT {

    private static final String BASE = "https://finanzas.example.org";
    private static final Pattern LINK = Pattern.compile(Pattern.quote(BASE) + "/(register|reset)\\?token=([A-Za-z0-9_-]{43})");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private AccountTokenService tokens;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private java.time.Clock clock;

    private long boss;
    private long ana;
    private AppUserPrincipal adminPrincipal;

    @BeforeEach
    void seed() {
        cleanUp();
        boss = account("boss@example.com", UserRole.ADMIN);
        ana = account("ana@example.com", UserRole.USER);
        adminPrincipal = new AppUserPrincipal(boss, "boss@example.com", "{noop}unused", UserRole.ADMIN, true);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM contact_request");
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM category_budgets");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM users");
    }

    private long account(String email, UserRole role) {
        return users.saveAndFlush(new User(email, "$2a$10$secret-hash-marker", role, Instant.parse("2026-10-01T08:00:00Z")))
                .getId();
    }

    private boolean enabled(long id) {
        return jdbc.queryForObject("SELECT enabled FROM users WHERE id = ?", Boolean.class, id);
    }

    private long contactRequest(String name, Instant createdAt) {
        jdbc.update("INSERT INTO contact_request (name, contact, current_methods, other_app, other_apps_feedback, wish,"
                + " locale, created_at) VALUES (?, ?, 'OTHER_APP', 'Fintonic', 'Too many ads.\nAnd slow.', ?, 'it', ?)",
                name, name.toLowerCase() + "@example.org", "Wish of " + name, java.sql.Timestamp.from(createdAt));
        return jdbc.queryForObject("SELECT id FROM contact_request WHERE name = ?", Long.class, name);
    }

    private int contactRequestCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM contact_request", Integer.class);
    }

    private int tokenCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class);
    }

    private static String rawTokenIn(String body, String purposePath) {
        Matcher matcher = LINK.matcher(body);
        assertThat(matcher.find()).as("a %s link in the page", purposePath).isTrue();
        assertThat(matcher.group(1)).isEqualTo(purposePath);
        return matcher.group(2);
    }

    // ---- who may open the panel -----------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/admin/invitations", "/admin/activity", "/admin/requests"})
    void anonymousVisitorsGetNotFoundNotALoginRedirect(String path) throws Exception {
        mockMvc.perform(get(path))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("Location"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/users/enable", "/admin/users/disable", "/admin/users/reset", "/admin/resets/revoke", "/admin/resets/regenerate",
            "/admin/invitations", "/admin/invitations/revoke", "/admin/invitations/regenerate",
            "/admin/requests/handled", "/admin/requests/delete", "/admin/requests/invite"})
    void anonymousPostsGetNotFoundWithOrWithoutACsrfToken(String path) throws Exception {
        mockMvc.perform(post(path).param("id", "1")).andExpect(status().isNotFound());
        mockMvc.perform(post(path).with(csrf()).param("id", "1")).andExpect(status().isNotFound());
        assertThat(enabled(ana)).isTrue();
        assertThat(tokenCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/admin/invitations", "/admin/activity", "/admin/requests"})
    void aSignedInNormalUserGetsNotFound(String path) throws Exception {
        mockMvc.perform(get(path).with(user(TestUsers.principal(ana))))
                .andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/users/enable", "/admin/users/disable", "/admin/users/reset", "/admin/resets/revoke", "/admin/resets/regenerate",
            "/admin/invitations", "/admin/invitations/revoke", "/admin/invitations/regenerate",
            "/admin/requests/handled", "/admin/requests/delete", "/admin/requests/invite"})
    void aSignedInNormalUserCannotPostAnythingEvenWithoutACsrfToken(String path) throws Exception {
        mockMvc.perform(post(path).with(user(TestUsers.principal(ana))).param("id", String.valueOf(boss)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(path).with(user(TestUsers.principal(ana))).with(csrf()).param("id", String.valueOf(boss)))
                .andExpect(status().isNotFound());
        assertThat(enabled(boss)).isTrue();
        assertThat(tokenCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/users/enable", "/admin/users/disable", "/admin/users/reset", "/admin/resets/revoke", "/admin/resets/regenerate",
            "/admin/invitations", "/admin/invitations/revoke", "/admin/invitations/regenerate",
            "/admin/requests/handled", "/admin/requests/delete", "/admin/requests/invite"})
    void everyAdminPostWithoutACsrfTokenIsForbidden(String path) throws Exception {
        mockMvc.perform(post(path).with(user(adminPrincipal)).param("id", String.valueOf(ana)))
                .andExpect(status().isForbidden());
        assertThat(enabled(ana)).isTrue();
        assertThat(tokenCount()).isZero();
    }

    @Test
    void theAdminRootIsTheHomePageNotARedirect() throws Exception {
        mockMvc.perform(get("/admin").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().string(containsString("Usuarios activos")));
    }

    @Test
    void theRestOfTheAppKeepsItsLoginRedirectAndItsPlain403() throws Exception {
        mockMvc.perform(get("/dashboard")).andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/login")));
        mockMvc.perform(post("/tone").with(user(TestUsers.principal(ana))).param("tone", "angry"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/login").param("email", "ana@example.com").param("password", "x"))
                .andExpect(status().isForbidden());
    }

    // ---- activity and disabled users ------------------------------------------------------

    @Test
    void theActivityPageListsWhatTheAdminDidWithoutAnyTokenOrLink() throws Exception {
        String invitation = rawTokenIn(mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                .param("label", "for Ben")).andReturn().getResponse().getContentAsString(), "register");
        String reset = rawTokenIn(mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString(), "reset");
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(ana)));

        String body = mockMvc.perform(get("/admin/activity").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("boss@example.com", "ana@example.com", "Cuenta desactivada", "Enlace de restablecimiento generado",
                "Invitaste a for Ben");
        // The note the admin typed is shown (it is the point of the detail); the link and the token never are.
        assertThat(body).contains("Invitaste a for Ben");
        assertThat(body).doesNotContain(invitation).doesNotContain(reset);
        assertThat(jdbc.queryForList("SELECT action FROM account_audit ORDER BY id", String.class))
                .containsExactly("INVITATION_ISSUED", "RESET_ISSUED", "USER_DISABLED");
    }

    @Test
    void theActivitySearchFiltersAndShowsAnEmptyMessage() throws Exception {
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(ana)));

        String hit = mockMvc.perform(get("/admin/activity").param("q", "ANA@").with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String byId = mockMvc.perform(get("/admin/activity").param("q", String.valueOf(ana)).with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String miss = mockMvc.perform(get("/admin/activity").param("q", "nobody").with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(hit).contains("Cuenta desactivada").contains("method=\"get\"").contains("value=\"ANA@\"");
        assertThat(byId).contains("Cuenta desactivada");
        assertThat(miss).doesNotContain("Cuenta desactivada").contains("Ninguna actividad coincide");
    }

    @Test
    void theActivitySearchEchoesTheQueryEscaped() throws Exception {
        String body = mockMvc.perform(get("/admin/activity").param("q", "\"><script>alert(1)</script>")
                        .with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("<script>alert(1)").contains("&lt;script&gt;");
    }

    @Test
    void aNormalUserGetsNotFoundOnTheActivitySearchToo() throws Exception {
        mockMvc.perform(get("/admin/activity").param("q", "ana").with(user(TestUsers.principal(ana))))
                .andExpect(status().isNotFound());
    }

    private void auditAt(Long actor, Long target, String action, Instant at) {
        jdbc.update("INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)"
                + " VALUES (?, ?, ?, NULL, ?)", actor, target, action, java.sql.Timestamp.from(at));
    }

    /** Where the day header with exactly this label starts; fails when there is none. */
    private static int dayHeader(String body, String label) {
        Matcher header = Pattern.compile("<h3 class=\"admin-day\"[^>]*>\\s*" + Pattern.quote(label) + "\\s*</h3>")
                .matcher(body);
        assertThat(header.find()).as("a day header %s", label).isTrue();
        return header.start();
    }

    @Test
    void theActivityIsATimelineOfDaysInTheViewersZoneNewestFirst() throws Exception {
        // Noon of today and of yesterday in the default zone (Europe/Rome), from the application clock: never on the
        // wrong side of a midnight or a clock change, whenever the test runs.
        java.time.ZoneId rome = java.time.ZoneId.of("Europe/Rome");
        java.time.LocalDate todayInRome = clock.instant().atZone(rome).toLocalDate();
        Instant yesterdayNoon = todayInRome.minusDays(1).atTime(12, 0).atZone(rome).toInstant();
        auditAt(boss, ana, "USER_DISABLED", todayInRome.atTime(12, 0).atZone(rome).toInstant());
        auditAt(boss, ana, "USER_ENABLED", yesterdayNoon);
        // A Monday of a past year, at noon in Rome: printed as a date with its year.
        auditAt(boss, null, "RESET_ISSUED", Instant.parse("2025-01-06T11:00:00Z"));

        String es = activityPage("es");
        String it = activityPage("it");

        int today = dayHeader(es, "Hoy");
        int yesterday = dayHeader(es, "Ayer");
        int older = dayHeader(es, "lunes 6 de enero de 2025");
        assertThat(today).isLessThan(yesterday);
        assertThat(yesterday).isLessThan(older);
        assertThat(es.indexOf("Cuenta desactivada")).isBetween(today, yesterday);
        assertThat(es.indexOf("Cuenta activada")).isBetween(yesterday, older);
        assertThat(dayHeader(it, "Oggi")).isLessThan(dayHeader(it, "Ieri"));
        assertThat(dayHeader(it, "lunedì 6 gennaio 2025")).isPositive();
        // The headers say the day, so under any day but today the time is only the clock time.
        assertThat(es).contains("<time datetime=\"" + yesterdayNoon + "\" title=\"")
                .containsPattern("<time datetime=\"" + yesterdayNoon + "\" title=\"[^\"]*\">12:00</time>")
                .containsPattern("<time datetime=\"2025-01-06T11:00:00Z\" title=\"[^\"]*\">12:00</time>");
        // h1 (the page), then the hidden h2 of the section, then a h3 per day.
        assertThat(es.indexOf("<h2 class=\"visually-hidden\">Actividad</h2>")).isBetween(0, today);
        assertThat(es).contains("class=\"admin-feed admin-timeline\"").contains("class=\"admin-feed-icon\"")
                .contains("<svg class=\"admin-icon\" viewBox=\"0 0 24 24\" aria-hidden=\"true\" focusable=\"false\">");
        assertThat(es).doesNotContainPattern("\\sstyle=").doesNotContainPattern("\\son[a-z]+=\"")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>").doesNotContain("??");
    }

    @Test
    void theDaysFollowTheTzCookie() throws Exception {
        // 02:30Z on Monday 6 January 2025 is 03:30 that Monday in Rome but 23:30 on Sunday the 5th in Buenos Aires.
        auditAt(boss, ana, "USER_DISABLED", Instant.parse("2025-01-06T02:30:00Z"));

        String rome = activityPage("es");
        String buenosAires = mockMvc.perform(get("/admin/activity").with(user(adminPrincipal)).cookie(
                        new jakarta.servlet.http.Cookie("lang", "es"),
                        new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        dayHeader(rome, "lunes 6 de enero de 2025");
        assertThat(rome).contains(">03:30</time>").doesNotContain("domingo 5 de enero de 2025");
        dayHeader(buenosAires, "domingo 5 de enero de 2025");
        assertThat(buenosAires).contains(">23:30</time>").doesNotContain("lunes 6 de enero de 2025");
    }

    @Test
    void theActivitySearchIsAStyledSearchFieldThatPasswordManagersLeaveAlone() throws Exception {
        String es = activityPage("es");
        String it = activityPage("it");

        Matcher input = Pattern.compile("<input id=\"activitySearch\"[^>]*>").matcher(es);
        assertThat(input.find()).isTrue();
        // A search field that no browser or password manager mistakes for a login: the contract, not the styling.
        assertThat(input.group()).contains("type=\"search\"", "name=\"q\"", "maxlength=\"254\"",
                "autocomplete=\"off\"", "spellcheck=\"false\"", "autocapitalize=\"off\"", "data-1p-ignore",
                "data-lpignore=\"true\"", "data-bwignore", "placeholder=\"nombre, número o parte del mail\"");
        assertThat(es).containsPattern("<form [^>]*action=\"/admin/activity\"[^>]*method=\"get\"[^>]*role=\"search\"")
                .containsPattern("<label [^>]*for=\"activitySearch\"");
        String esLabel = es.substring(es.indexOf("<label"), es.indexOf("</label>"));
        assertThat(esLabel).contains("Buscar en la actividad");
        String itLabel = it.substring(it.indexOf("<label"), it.indexOf("</label>"));
        assertThat(itLabel).contains("Cerca nell&#39;attività");
        assertThat(it).contains("placeholder=\"nome, numero o parte della mail\"");
        for (String label : new String[] {esLabel, itLabel}) {
            assertThat(label.toLowerCase(java.util.Locale.ROOT)).doesNotContain("email").doesNotContain("correo")
                    .doesNotContain("mail");
        }
    }

    @Test
    void anEmptyActivityAndAnEmptySearchSayWhichOneItIs() throws Exception {
        String none = activityPage("es");
        String miss = mockMvc.perform(get("/admin/activity").param("q", "  nobody  ").with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(none).contains("Todavía no hay actividad").doesNotContain("admin-day")
                .doesNotContain("Ninguna actividad coincide");
        assertThat(miss).contains("Ninguna actividad coincide").contains("value=\"nobody\"")
                .doesNotContain("admin-day").doesNotContain("Todavía no hay actividad");
    }

    private void audit(Long actor, Long target, String action, String detail) {
        jdbc.update("INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)"
                + " VALUES (?, ?, ?, ?, NOW())", actor, target, action, detail);
    }

    private String activityPage(String language) throws Exception {
        return mockMvc.perform(get("/admin/activity").cookie(new jakarta.servlet.http.Cookie("lang", language))
                        .with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private long issueInvitation(String label) throws Exception {
        mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()).param("label", label));
        return jdbc.queryForObject("SELECT id FROM account_token WHERE label = ?", Long.class, label);
    }

    @Test
    void theActivityPageSaysInSpanishWhatHappenedResolvingTheNamesFromTheLiveRows() throws Exception {
        long inviteAna = issueInvitation("Ana");   // also audits INVITATION_ISSUED
        long inviteBen = issueInvitation("Ben");
        long request = contactRequest("Lucía", Instant.parse("2026-10-12T09:00:00Z"));
        audit(boss, null, "INVITATION_REVOKED", "invitation:" + inviteBen);
        audit(ana, null, "INVITATION_USED", "invitation:" + inviteAna);
        audit(ana, null, "RESET_USED", null);
        audit(null, null, "REQUEST_RECEIVED", "request:" + request);
        for (String channel : new String[] {"WHATSAPP", "EMAIL", "SHARE", "COPY"}) {
            audit(boss, null, "INVITATION_SHARED", "invitation:" + inviteAna + ":" + channel);
        }

        String body = activityPage("es");

        assertThat(body).contains("Invitaste a Ana", "Invitaste a Ben", "Revocaste la invitación de Ben",
                "Ana se registró con tu invitación", "ana@example.com restableció su contraseña con un enlace de restablecimiento",
                "Llegó una solicitud de Lucía", "Compartiste la invitación de Ana por WhatsApp",
                "Compartiste la invitación de Ana por correo",
                "Compartiste la invitación de Ana con el menú de compartir",
                "Compartiste la invitación de Ana copiando el enlace");
        assertThat(body).doesNotContain("??").doesNotContain("null").doesNotContain("copiar o compartir");
    }

    @Test
    void theActivityPageSaysInItalianWhatHappenedResolvingTheNamesFromTheLiveRows() throws Exception {
        long inviteAna = issueInvitation("Ana");
        long request = contactRequest("Lucía", Instant.parse("2026-10-12T09:00:00Z"));
        audit(ana, null, "INVITATION_USED", "invitation:" + inviteAna);
        audit(null, null, "REQUEST_RECEIVED", "request:" + request);
        audit(boss, null, "INVITATION_SHARED", "invitation:" + inviteAna + ":WHATSAPP");
        audit(boss, null, "INVITATION_SHARED", "invitation:" + inviteAna + ":COPY");

        String body = activityPage("it");

        assertThat(body).contains("Hai invitato Ana", "Ana ha creato l&#39;account con il tuo invito",
                "È arrivata una richiesta di Lucía", "Hai condiviso l&#39;invito di Ana su WhatsApp",
                "Hai condiviso l&#39;invito di Ana copiando il link");
        assertThat(body).doesNotContain("??").doesNotContain("null");
    }

    @Test
    void deletingARequestTurnsItsActivityRowIntoADeletedOneWithoutTheName() throws Exception {
        long request = contactRequest("Lucía", Instant.parse("2026-10-12T09:00:00Z"));
        audit(null, null, "REQUEST_RECEIVED", "request:" + request);
        assertThat(activityPage("es")).contains("Llegó una solicitud de Lucía");

        mockMvc.perform(post("/admin/requests/delete").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(request)));

        String es = activityPage("es");
        assertThat(es).contains("Llegó una solicitud eliminada").doesNotContain("Lucía");
        assertThat(activityPage("it")).contains("È arrivata una richiesta eliminata").doesNotContain("Lucía");
        assertThat(jdbc.queryForList("SELECT detail FROM account_audit", String.class))
                .containsExactly("request:" + request);
    }

    @Test
    void aDeletedInvitationReadsAsDeletedAndOneWithoutANoteAsWithoutANote() throws Exception {
        long gone = issueInvitation("Ben");
        mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()));
        jdbc.update("DELETE FROM account_token WHERE id = ?", gone);

        String body = activityPage("es");

        assertThat(body).contains("Creaste una invitación eliminada").contains("Creaste una invitación sin nota")
                .doesNotContain("Ben");
    }

    @Test
    void anEntryWithoutAActorShowsNoActorAndAPersonsOwnEventIsNotLabelledAdmin() throws Exception {
        long inviteAna = issueInvitation("Ana");
        long request = contactRequest("Lucía", Instant.parse("2026-10-12T09:00:00Z"));
        audit(null, null, "REQUEST_RECEIVED", "request:" + request);
        audit(ana, null, "INVITATION_USED", "invitation:" + inviteAna);

        String body = activityPage("es");

        String received = body.substring(body.indexOf("Llegó una solicitud de Lucía"));
        received = received.substring(0, received.indexOf("</li>"));
        assertThat(received).doesNotContain("Administrador").doesNotContain("Persona");
        String used = body.substring(body.indexOf("Ana se registró con tu invitación"));
        used = used.substring(0, used.indexOf("</li>"));
        assertThat(used).contains("Persona").contains("ana@example.com").doesNotContain("Administrador");
    }

    @Test
    void anOldEntryWithoutAReferenceKeepsItsPlainTitleAndShowsNoFreeText() throws Exception {
        audit(boss, null, "INVITATION_ISSUED", null);
        audit(ana, null, "INVITATION_USED", null);
        audit(boss, null, "INVITATION_SHARED", null);
        audit(null, null, "REQUEST_RECEIVED", "Lucía");

        String body = activityPage("es");

        assertThat(body).contains("Invitación creada", "Registro con una invitación", "Invitación compartida",
                "Solicitud recibida");
        assertThat(body).doesNotContain("Invitaste a").doesNotContain("Lucía").doesNotContain("null");
    }

    @Test
    void theNamesShownInTheActivityAreEscaped() throws Exception {
        long request = contactRequest("<script>alert(1)</script>", Instant.parse("2026-10-12T09:00:00Z"));
        audit(null, null, "REQUEST_RECEIVED", "request:" + request);

        String body = activityPage("es");

        assertThat(body).doesNotContain("<script>alert(1)").contains("&lt;script&gt;alert(1)&lt;/script&gt;");
    }

    // ---- the share channel report ---------------------------------------------------------

    private String shareDetails() {
        return String.join("|", jdbc.queryForList(
                "SELECT actor_user_id || ':' || detail FROM account_audit WHERE action = 'INVITATION_SHARED'",
                String.class));
    }

    @Test
    void anAdminsShareClickIsRecordedAsAReferenceWithTheChannelAndAnswers204() throws Exception {
        long id = issueInvitation("Ana");

        for (String channel : new String[] {"WHATSAPP", "SHARE", "COPY", "EMAIL"}) {
            mockMvc.perform(post("/admin/invitations/" + id + "/shared").with(user(adminPrincipal)).with(csrf())
                            .param("ch", channel))
                    .andExpect(status().isNoContent());
        }

        assertThat(shareDetails()).isEqualTo(String.join("|", boss + ":invitation:" + id + ":WHATSAPP",
                boss + ":invitation:" + id + ":SHARE", boss + ":invitation:" + id + ":COPY",
                boss + ":invitation:" + id + ":EMAIL"));
        assertThat(jdbc.queryForList("SELECT detail FROM account_audit", String.class)).noneMatch(d -> d.contains("Ana"));
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit WHERE action = 'INVITATION_SHARED'",
                Long.class)).containsOnlyNulls();
    }

    @Test
    void theShareReportNeedsACsrfToken() throws Exception {
        long id = issueInvitation("Ana");

        mockMvc.perform(post("/admin/invitations/" + id + "/shared").with(user(adminPrincipal))
                        .param("ch", "EMAIL"))
                .andExpect(status().isForbidden());

        assertThat(shareDetails()).isEmpty();
    }

    @Test
    void anonymousVisitorsAndNormalUsersGetNotFoundOnTheShareReportAndNothingIsRecorded() throws Exception {
        long id = issueInvitation("Ana");
        String path = "/admin/invitations/" + id + "/shared";

        mockMvc.perform(post(path).param("ch", "EMAIL")).andExpect(status().isNotFound());
        mockMvc.perform(post(path).with(csrf()).param("ch", "EMAIL")).andExpect(status().isNotFound());
        mockMvc.perform(post(path).with(user(TestUsers.principal(ana))).with(csrf()).param("ch", "EMAIL"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(path).with(user(adminPrincipal))).andExpect(status().isMethodNotAllowed());

        assertThat(shareDetails()).isEmpty();
    }

    @Test
    void anUnknownOrMissingChannelIsABadRequestAndAnUnknownInvitationIsNotFound() throws Exception {
        long id = issueInvitation("Ana");
        String path = "/admin/invitations/" + id + "/shared";

        for (String channel : new String[] {"SMS", "whatsapp", "COPY_SHARE", ""}) {
            mockMvc.perform(post(path).with(user(adminPrincipal)).with(csrf()).param("ch", channel))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post(path).with(user(adminPrincipal)).with(csrf())).andExpect(status().isBadRequest());
        mockMvc.perform(post("/admin/invitations/987654/shared").with(user(adminPrincipal)).with(csrf())
                        .param("ch", "EMAIL"))
                .andExpect(status().isNotFound());

        assertThat(shareDetails()).isEmpty();
    }

    @Test
    void aResetLinkIsNotAnInvitationToShare() throws Exception {
        mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana)));
        long resetId = jdbc.queryForObject("SELECT id FROM account_token WHERE purpose = 'PASSWORD_RESET'",
                Long.class);

        mockMvc.perform(post("/admin/invitations/" + resetId + "/shared").with(user(adminPrincipal)).with(csrf())
                        .param("ch", "EMAIL"))
                .andExpect(status().isNotFound());

        assertThat(shareDetails()).isEmpty();
    }

    @Test
    void anInvitationThatIsUsedRevokedOrExpiredCannotBeSharedAnymore() throws Exception {
        long used = issueInvitation("Used");
        long revoked = issueInvitation("Revoked");
        long expired = issueInvitation("Expired");
        jdbc.update("UPDATE account_token SET used_at = NOW() WHERE id = ?", used);
        jdbc.update("UPDATE account_token SET revoked_at = NOW() WHERE id = ?", revoked);
        jdbc.update("UPDATE account_token SET expires_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), expired);

        for (long id : new long[] {used, revoked, expired}) {
            mockMvc.perform(post("/admin/invitations/" + id + "/shared").with(user(adminPrincipal)).with(csrf())
                            .param("ch", "WHATSAPP"))
                    .andExpect(status().isConflict());
        }

        assertThat(shareDetails()).isEmpty();
    }

    @Test
    void theIssuedInvitationCardCarriesTheShareDataAndNeverTheTokenInAnAttribute() throws Exception {
        String body = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                        .param("label", "Ana"))
                .andReturn().getResponse().getContentAsString();
        String raw = rawTokenIn(body, "register");
        long id = jdbc.queryForObject("SELECT id FROM account_token WHERE label = 'Ana'", Long.class);

        assertThat(body).contains("data-share-url=\"/admin/invitations/" + id + "/shared\"")
                .containsPattern("data-csrf=\"[^\"]+\"")
                .contains("data-share-channel=\"WHATSAPP\"").contains("data-share-channel=\"SHARE\"")
                .contains("data-share-channel=\"COPY\"")
                .doesNotContainPattern("\\son[a-z]+=\"").doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>");
        // The link is in the textarea and in the share text by design; no data attribute of the page holds it.
        assertThat(java.util.regex.Pattern.compile("data-[a-z-]+=\"[^\"]*\"").matcher(body).results()
                .map(java.util.regex.MatchResult::group)).noneMatch(attribute -> attribute.contains(raw)
                && !attribute.startsWith("data-share-text="));
        assertThat(body).doesNotContain("/shared?").doesNotContain("shared/" + raw);
    }

    @Test
    void theIssuedResetCardHasNoShareReportAttributes() throws Exception {
        String body = mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)))
                .andReturn().getResponse().getContentAsString();

        assertThat(rawTokenIn(body, "reset")).isNotBlank();
        assertThat(body).contains("class=\"issued-actions\"").doesNotContain("data-share-url")
                .doesNotContain("data-share-channel").doesNotContain("data-csrf").doesNotContain("/shared");
    }

    @Test
    void theContactRequestInviteCardOffersTheSameShareReport() throws Exception {
        long request = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        jdbc.update("UPDATE contact_request SET contact = 'ana@example.org', contact_channel = 'EMAIL' WHERE id = ?",
                request);

        String body = mockMvc.perform(post("/admin/requests/invite").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(request)))
                .andReturn().getResponse().getContentAsString();

        long invitation = jdbc.queryForObject("SELECT id FROM account_token WHERE label = 'Ana'", Long.class);
        assertThat(body).contains("data-share-url=\"/admin/invitations/" + invitation + "/shared\"")
                .contains("data-share-channel=\"EMAIL\"").contains("data-share-channel=\"COPY\"");
    }

    @Test
    void theActivityPageIsReadOnly() throws Exception {
        String body = mockMvc.perform(get("/admin/activity").with(user(adminPrincipal)))
                .andReturn().getResponse().getContentAsString();

        // The only admin form is the GET search; no admin action is offered.
        assertThat(body).doesNotContain("action=\"/admin/users").doesNotContain("action=\"/admin/invitations")
                .doesNotContain("action=\"/admin/resets");
        mockMvc.perform(post("/admin/activity").with(user(adminPrincipal)).with(csrf()))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void aResetLinkForADisabledUserIsRefusedWithAMessage() throws Exception {
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", ana);

        mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(redirectedUrl("/admin/users?selected=" + ana))
                .andExpect(flash().attribute("error", "admin.error.resetDisabled"));

        assertThat(tokenCount()).isZero();
    }

    @Test
    void theAdminLinkIsInTheNavOnlyForAdmins() throws Exception {
        mockMvc.perform(get("/settings").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/admin\"")));
        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(ana))))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("/admin"))));
    }

    @Test
    void theHeaderControlsKeepAnAccessibleNameWhenTheyCollapseToIcons() throws Exception {
        String body = mockMvc.perform(get("/settings").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // On narrow screens the visible text is hidden by CSS: the aria-label carries the name.
        assertThat(body).containsPattern("<a [^>]*href=\"/admin\"[^>]*aria-label=\"Administración\"");
        assertThat(body).containsPattern("<button [^>]*aria-label=\"Salir\"");
        assertThat(count(body, "class=\"topbar-label\"")).as("visible text kept for wider screens")
                .isGreaterThanOrEqualTo(2);
    }

    // ---- the user list --------------------------------------------------------------------

    @Test
    void theUserListShowsAccountDetailsAndNeverHashesOrFinancialData() throws Exception {
        users.recordLogin(ana, Instant.parse("2026-10-09T12:34:00Z"));
        Category groceries = categories.save(new Category(ana, "Supermercado", "supermercado"));
        transactions.save(new Transaction(ana, TransactionType.EXPENSE, new BigDecimal("987654.32"), "EUR",
                LocalDate.of(2026, 10, 5), "Ana-private-concept", groceries));

        String body = mockMvc.perform(get("/admin/users").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("boss@example.com", "ana@example.com", "datetime=\"2026-10-01T08:00:00Z\"", "datetime=\"2026-10-09T12:34:00Z\"");
        assertThat(body).doesNotContain("secret-hash-marker", "987654", "Ana-private-concept", "Supermercado");
    }

    @Test
    void everyFormCarriesACsrfFieldAndOnlyNormalUsersGetAResetButton() throws Exception {
        long ben = account("ben@example.com", UserRole.USER);

        long resetForms = 0;
        for (long id : new long[] {boss, ana, ben}) {
            String body = mockMvc.perform(get("/admin/users").param("selected", String.valueOf(id))
                            .with(user(adminPrincipal)))
                    .andReturn().getResponse().getContentAsString();
            long here = count(body, "action=\"/admin/users/reset\"");
            assertThat(here).as("the detail of #%d has at most one reset form", id).isLessThanOrEqualTo(1);
            resetForms += here;
            // The search is the only GET form; every POST form carries the token.
            long forms = count(body, "method=\"post\"") - count(body, "action=\"/logout\"");
            assertThat(count(body, "name=\"_csrf\"")).isGreaterThanOrEqualTo(forms);
        }
        assertThat(resetForms).as("one reset form per normal user, none for the admin").isEqualTo(2);
    }

    private static long count(String text, String needle) {
        long found = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            found++;
        }
        return found;
    }

    private String usersPage(String... params) throws Exception {
        var get = get("/admin/users").with(user(adminPrincipal));
        for (int i = 0; i < params.length; i += 2) {
            get = get.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(get).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** Sets when the account was created and last signed in, in days before now (null: never signed in). */
    private void age(long id, int createdDaysAgo, Integer lastLoginDaysAgo) {
        Instant now = clock.instant();
        jdbc.update("UPDATE users SET created_at = ?, last_login_at = ? WHERE id = ?",
                java.sql.Timestamp.from(now.minus(java.time.Duration.ofDays(createdDaysAgo))),
                lastLoginDaysAgo == null ? null
                        : java.sql.Timestamp.from(now.minus(java.time.Duration.ofDays(lastLoginDaysAgo))), id);
    }

    private static String filterOption(String param, String label, long count) {
        return "href=\"/admin/users" + (param.isEmpty() ? "" : "\\?filter=" + param) + "\"[^>]*>\\s*<span>" + label
                + "</span>\\s*<span class=\"admin-count-plain\">" + count + "</span>";
    }

    @Test
    void theFiltersCountAndListActiveInactiveAndDisabledAccounts() throws Exception {
        age(boss, 90, 0);
        age(ana, 90, 1);
        long fresh = account("fresh@example.com", UserRole.USER);
        age(fresh, 5, null);
        long old = account("old@example.com", UserRole.USER);
        age(old, 60, null);
        long dormant = account("dormant@example.com", UserRole.USER);
        age(dormant, 90, 45);
        long off = account("off@example.com", UserRole.USER);
        age(off, 90, 2);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", off);

        String all = usersPage();
        assertThat(all).containsPattern(filterOption("", "Todos", 6))
                .containsPattern(filterOption("active", "Activos", 3))
                .containsPattern(filterOption("inactive", "Inactivos", 2))
                .containsPattern(filterOption("disabled", "Desactivados", 1))
                .contains("fresh@example.com", "old@example.com", "dormant@example.com", "off@example.com");

        assertThat(usersPage("filter", "active")).contains("boss@example.com", "ana@example.com", "fresh@example.com")
                .doesNotContain("old@example.com", "dormant@example.com", "off@example.com");
        assertThat(usersPage("filter", "inactive")).contains("old@example.com", "dormant@example.com")
                .doesNotContain("ana@example.com", "fresh@example.com", "off@example.com");
        assertThat(usersPage("filter", "disabled")).contains("off@example.com", "Desactivada")
                .doesNotContain("ana@example.com", "old@example.com");
        assertThat(usersPage("filter", "bogus")).as("an unknown filter lists everyone")
                .contains("old@example.com", "off@example.com");
    }

    @Test
    void theSearchMatchesAnEmailFragmentOrAnExactId() throws Exception {
        long ben = account("ben@example.com", UserRole.USER);

        assertThat(usersPage("q", "ANA@EX")).contains("ana@example.com").doesNotContain("ben@example.com")
                .as("the counts follow the search")
                .containsPattern("href=\"/admin/users\\?q=ANA%40EX\"[^>]*>\\s*<span>Todos</span>\\s*"
                        + "<span class=\"admin-count-plain\">1</span>");
        assertThat(usersPage("q", String.valueOf(ben))).contains("ben@example.com").doesNotContain("ana@example.com");
        assertThat(usersPage("q", "nobody")).contains("Ningún usuario coincide con la búsqueda.")
                .doesNotContain("ana@example.com");
        // A row link keeps the search, so the list stays narrowed while one account is open.
        assertThat(usersPage("q", "ben")).contains("href=\"/admin/users?q=ben&amp;selected=" + ben + "\"");
    }

    @Test
    void anInvalidOrUnknownSelectionShowsThePlainList() throws Exception {
        for (String selected : new String[] {"abc", "-1", "0", "987654", ""}) {
            assertThat(usersPage("selected", selected)).as("selected=%s", selected)
                    .doesNotContain("id=\"userDetailHeading\"").doesNotContain("<tr aria-current")
                    .contains("Elegí un usuario de la lista para verlo.")
                    .doesNotContain("class=\"admin-shell is-detail\"");
        }
    }

    @Test
    void theSelectedAccountOpensARegionNamedAfterItWithItsHistory() throws Exception {
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(ana)));

        String body = usersPage("selected", String.valueOf(ana));

        assertThat(body).containsPattern("<section class=\"admin-pane-detail\"\\s+aria-labelledby=\"userDetailHeading\">")
                .containsPattern("<h2 id=\"userDetailHeading\"[^>]*>ana@example.com</h2>")
                .containsPattern("<tr aria-current=\"true\">\\s*<td>\\s*<a class=\"admin-who\" href=\"/admin/users\\?selected="
                        + ana + "\"")
                .contains("class=\"admin-shell is-detail\"");
        String history = body.substring(body.indexOf("id=\"userHistoryHeading\""));
        assertThat(history).contains("Cuenta desactivada");
        // A disabled account offers "enable" and no reset link.
        assertThat(body).contains("action=\"/admin/users/enable\"").doesNotContain("action=\"/admin/users/reset\"")
                .doesNotContain("action=\"/admin/users/disable\"");
    }

    @Test
    void anAccountTheFilterLeavesOutCanStillBeSelected() throws Exception {
        age(ana, 90, 1);
        long off = account("off@example.com", UserRole.USER);
        age(off, 90, 2);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", off);

        String body = usersPage("filter", "active", "selected", String.valueOf(off));

        assertThat(body).containsPattern("<section class=\"admin-pane-detail\"\s+aria-labelledby=\"userDetailHeading\">")
                .containsPattern("<h2 id=\"userDetailHeading\"[^>]*>off@example.com</h2>")
                .contains("class=\"admin-shell is-detail\"").contains("action=\"/admin/users/enable\"")
                .doesNotContain("<tr aria-current");
        String list = body.substring(0, body.indexOf("id=\"userDetailHeading\""));
        assertThat(list).as("the filtered list itself still leaves the account out").doesNotContain("off@example.com")
                .contains("ana@example.com");
    }

    @Test
    void theActionsComeBackToTheSameAccountFilterAndSearch() throws Exception {
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)).param("filter", "active").param("q", "ana@"))
                .andExpect(redirectedUrl("/admin/users?filter=active&q=ana%40&selected=" + ana))
                .andExpect(flash().attribute("notice", "admin.users.disabledNotice"));
        mockMvc.perform(post("/admin/users/enable").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)).param("filter", "nonsense"))
                .andExpect(redirectedUrl("/admin/users?selected=" + ana));
    }

    @Test
    void aNewResetLinkIsShownOnlyInTheResponseInsideThatAccountsDetail() throws Exception {
        long ben = account("ben@example.com", UserRole.USER);
        age(ben, 1, null);
        age(ana, 90, 1);

        MvcResult issued = mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)).param("filter", "active").param("q", "example"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andReturn();
        String body = issued.getResponse().getContentAsString();
        String raw = rawTokenIn(body, "reset");

        assertThat(issued.getFlashMap().isEmpty()).as("no flash attribute").isTrue();
        assertThat(issued.getResponse().getRedirectedUrl()).isNull();
        int detail = body.indexOf("<h2 id=\"userDetailHeading\"");
        assertThat(detail).as("ana's detail is open").isPositive();
        assertThat(body.substring(detail)).startsWith("<h2 id=\"userDetailHeading\" class=\"admin-detail-title\">ana@example.com")
                .contains(raw);
        assertThat(body.indexOf(raw)).as("the link sits in the detail panel, not above the list").isGreaterThan(detail);
        assertThat(body).containsPattern("<label class=\"field-label\" for=\"issuedLink\">Enlace</label>")
                .contains("ben@example.com").contains("name=\"q\" value=\"example\"");
        // The table now tags ana with her pending link, and no URL of this app carries the token.
        assertThat(body).contains("Restablecimiento pendiente");
        assertThat(Pattern.compile("(href|action)=\"[^\"]*\"").matcher(body).results().map(java.util.regex.MatchResult::group))
                .as("only the WhatsApp share link carries it, by design")
                .noneMatch(attribute -> attribute.contains(raw) && !attribute.startsWith("href=\"https://wa.me/"));
        assertThat(usersPage("selected", String.valueOf(ana))).doesNotContain(raw).contains("Restablecimiento pendiente");
        assertThat(usersPage("selected", String.valueOf(ben))).doesNotContain("id=\"issuedLink\"");
    }

    @Test
    void theUserSearchIsNotAnEmailFieldForPasswordManagers() throws Exception {
        String body = usersPage();

        Matcher input = Pattern.compile("<input id=\"userSearch\"[^>]*>").matcher(body);
        assertThat(input.find()).isTrue();
        assertThat(input.group()).contains("type=\"search\"", "autocomplete=\"off\"", "data-1p-ignore",
                "data-lpignore=\"true\"", "data-bwignore").doesNotContain("type=\"email\"");
        Matcher label = Pattern.compile("<label [^>]*for=\"userSearch\"[^>]*>([^<]*)</label>").matcher(body);
        assertThat(label.find()).isTrue();
        assertThat(label.group(1).strip()).isNotEmpty().doesNotContainIgnoringCase("mail")
                .doesNotContainIgnoringCase("correo");
        assertThat(body).containsPattern("<form [^>]*action=\"/admin/users\"[^>]*method=\"get\"");
    }

    @Test
    void theUsersScreenHasNoInlineStyleOrScript() throws Exception {
        String reset = mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString();

        for (String body : new String[] {usersPage(), usersPage("selected", String.valueOf(ana)), reset}) {
            assertThat(body).doesNotContainPattern("\\sstyle=").doesNotContainPattern("\\son[a-z]+=\"")
                    .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>");
        }
    }

    @Test
    void disablingAndEnablingAUserRedirectsBackWithANotice() throws Exception {
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/users?selected=" + ana))
                .andExpect(flash().attribute("notice", "admin.users.disabledNotice"));
        assertThat(enabled(ana)).isFalse();

        mockMvc.perform(post("/admin/users/enable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(redirectedUrl("/admin/users?selected=" + ana))
                .andExpect(flash().attribute("notice", "admin.users.enabledNotice"));
        assertThat(enabled(ana)).isTrue();
    }

    @Test
    void theLastEnabledAdminCannotDisableThemselves() throws Exception {
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(boss)))
                .andExpect(redirectedUrl("/admin/users?selected=" + boss))
                .andExpect(flash().attribute("error", "admin.error.lastAdmin"));

        assertThat(enabled(boss)).isTrue();
    }

    @Test
    void anAdminCanDisableAnotherAdmin() throws Exception {
        long second = account("second@example.com", UserRole.ADMIN);

        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(second)))
                .andExpect(flash().attribute("notice", "admin.users.disabledNotice"));

        assertThat(enabled(second)).isFalse();
    }

    @Test
    void anUnknownUserIsNotFoundAndANonNumericIdIsABadRequest() throws Exception {
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", "987654"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()).param("id", "abc"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/admin/users/disable").with(user(adminPrincipal)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    // ---- invitations ----------------------------------------------------------------------

    @Test
    void creatingAnInvitationShowsTheLinkOnceAndOnlyInThatResponse() throws Exception {
        MvcResult created = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                        .param("label", "for Ana"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        String body = created.getResponse().getContentAsString();
        String raw = rawTokenIn(body, "register");

        assertThat(created.getFlashMap().isEmpty()).as("no flash attribute").isTrue();
        assertThat(body).as("the link wraps inside its box instead of running off a phone screen")
                .containsPattern("<textarea [^>]*id=\"issuedLink\"[^>]*class=\"[^\"]*\\bissued-link\\b[^\"]*\"[^>]*readonly");
        assertThat(body).as("a copy button bound to the link through data attributes, no inline handler")
                .containsPattern("<button [^>]*type=\"button\"[^>]*data-copy-target=\"issuedLink\"")
                .contains("data-copy-status");
        assertThat(tokens.isRedeemable(raw, TokenPurpose.INVITATION)).isTrue();
        assertThat(jdbc.queryForList("SELECT token_hash FROM account_token", String.class)).doesNotContain(raw);
        mockMvc.perform(get("/admin/invitations").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("for Ana")))
                .andExpect(content().string(not(containsString(raw))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "es | /admin/invitations | label | for Ana | ¡Hola! Te invito a Mis Finanzas, mi app para organizar gastos. Creá tu cuenta con este enlace:",
            "it | /admin/invitations | label | for Ana | Ciao! Ti invito su Mis Finanzas, la mia app per organizzare le spese. Crea il tuo account con questo link:",
            "es | /admin/users/reset | id    | ANA     | Para elegir una nueva contraseña, usá este enlace:",
            "it | /admin/users/reset | id    | ANA     | Per scegliere una nuova password, usa questo link:"})
    void theIssuedLinkCanBeSharedThroughWhatsAppOrTheNativeShareSheet(String language, String path, String param,
                                                                      String value, String messagePrefix) throws Exception {
        String body = mockMvc.perform(post(path).with(user(adminPrincipal)).with(csrf()).header("Accept-Language", language)
                        .param(param, "ANA".equals(value) ? String.valueOf(ana) : value))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Matcher link = LINK.matcher(body);
        assertThat(link.find()).isTrue();
        String expected = messagePrefix + " " + link.group();

        Matcher whatsApp = Pattern.compile("<a\\s+[^>]*href=\"https://wa\\.me/\\?text=([^\"]*)\"[^>]*>").matcher(body);
        assertThat(whatsApp.find()).as("a WhatsApp link with no phone number").isTrue();
        String encoded = whatsApp.group(1);
        assertThat(encoded).as("fully percent-encoded, the link's own query included")
                .doesNotContain(" ", "&", "=", "+", "#")
                .contains("%3D" + link.group(2));
        assertThat(URLDecoder.decode(encoded, StandardCharsets.UTF_8)).isEqualTo(expected);
        assertThat(whatsApp.group()).containsPattern("\\starget=\"_blank\"")
                .containsPattern("\\srel=\"noopener noreferrer\"")
                .doesNotContain("onclick", "style=");

        assertThat(body).as("the native share button stays hidden until app.js finds navigator.share")
                .containsPattern("<button\\s+[^>]*type=\"button\"[^>]*\\shidden[\\s>][^>]*data-share-text=\""
                        + Pattern.quote(expected) + "\"");
    }

    @Test
    void theInvitationNoteExplainsItIsAPrivateLabel() throws Exception {
        String body = mockMvc.perform(get("/admin/invitations").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).containsPattern("<input [^>]*id=\"label\"[^>]*placeholder=\"[^\"]+\"")
                .containsPattern("<input [^>]*id=\"label\"[^>]*aria-describedby=\"labelHint\"")
                .contains("id=\"labelHint\"");
    }

    @Test
    void theResponsesThatRenderARawLinkAreNeverCached() throws Exception {
        for (org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request : java.util.List.of(
                post("/admin/invitations").param("label", "x"),
                post("/admin/users/reset").param("id", String.valueOf(ana)))) {
            MvcResult result = mockMvc.perform(request.with(user(adminPrincipal)).with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate"))
                    .andExpect(header().string("Pragma", "no-cache"))
                    .andExpect(header().string("Expires", "0"))
                    .andReturn();
            assertThat(LINK.matcher(result.getResponse().getContentAsString()).find()).isTrue();
        }
    }

    @Test
    void theLinkUsesTheConfiguredBaseUrlWhateverTheHostHeaderSays() throws Exception {
        String body = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                        .header("Host", "evil.example.com").header("X-Forwarded-Host", "evil.example.com")
                        .param("label", "x"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        rawTokenIn(body, "register");
        assertThat(body).doesNotContain("evil.example.com");
    }

    @Test
    void anOverlongLabelIsRejectedAndNothingIsIssued() throws Exception {
        mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()).param("label", "x".repeat(101)))
                .andExpect(status().isBadRequest());

        assertThat(tokenCount()).isZero();
    }

    @Test
    void revokingAnInvitationRedirectsWithoutAnyTokenAndKillsTheLink() throws Exception {
        String body = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()))
                .andReturn().getResponse().getContentAsString();
        String raw = rawTokenIn(body, "register");
        long id = jdbc.queryForObject("SELECT id FROM account_token", Long.class);

        MvcResult revoked = mockMvc.perform(post("/admin/invitations/revoke").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(id)))
                .andExpect(redirectedUrl("/admin/invitations?selected=" + id))
                .andExpect(flash().attribute("notice", "admin.invitations.revokedNotice"))
                .andReturn();

        assertThat(revoked.getFlashMap().toString()).doesNotContain(raw);
        assertThat(tokens.isRedeemable(raw, TokenPurpose.INVITATION)).isFalse();
        mockMvc.perform(post("/admin/invitations/revoke").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(id)))
                .andExpect(flash().attribute("error", "admin.invitations.notPending"));
    }

    @Test
    void regeneratingAnInvitationShowsTheNewLinkOnceAndOnlyInThatResponse() throws Exception {
        String first = rawTokenIn(mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                .param("label", "for Ana")).andReturn().getResponse().getContentAsString(), "register");
        long id = jdbc.queryForObject("SELECT id FROM account_token", Long.class);

        MvcResult regenerated = mockMvc.perform(post("/admin/invitations/regenerate").with(user(adminPrincipal))
                        .with(csrf()).param("id", String.valueOf(id)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(header().string("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate"))
                .andExpect(header().string("Pragma", "no-cache"))
                .andExpect(header().string("Expires", "0"))
                .andReturn();
        String second = rawTokenIn(regenerated.getResponse().getContentAsString(), "register");

        assertThat(regenerated.getFlashMap().isEmpty()).as("no flash attribute").isTrue();
        assertThat(second).isNotEqualTo(first);
        assertThat(tokens.isRedeemable(first, TokenPurpose.INVITATION)).isFalse();
        assertThat(tokens.isRedeemable(second, TokenPurpose.INVITATION)).isTrue();
        assertThat(jdbc.queryForList("SELECT token_hash FROM account_token", String.class)).doesNotContain(second);
        mockMvc.perform(get("/admin/invitations").with(user(adminPrincipal)))
                .andExpect(content().string(containsString("for Ana")))
                .andExpect(content().string(not(containsString(second))));
    }

    @Test
    void regeneratingAnInvitationThatIsNoLongerPendingRedirectsWithTheNotPendingFlash() throws Exception {
        mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()));
        long id = jdbc.queryForObject("SELECT id FROM account_token", Long.class);
        mockMvc.perform(post("/admin/invitations/revoke").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(id)));

        for (String target : new String[] {String.valueOf(id), "987654"}) {
            mockMvc.perform(post("/admin/invitations/regenerate").with(user(adminPrincipal)).with(csrf())
                            .param("id", target))
                    .andExpect(redirectedUrl("/admin/invitations"))
                    .andExpect(flash().attribute("error", "admin.invitations.notPending"));
        }
        assertThat(tokenCount()).isEqualTo(1);
    }

    // ---- password-reset links -------------------------------------------------------------

    @Test
    void issuingAResetLinkForANormalUserShowsItOnceAndListsItWithoutTheToken() throws Exception {
        MvcResult issued = mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        String raw = rawTokenIn(issued.getResponse().getContentAsString(), "reset");

        assertThat(issued.getFlashMap().isEmpty()).as("no flash attribute").isTrue();
        assertThat(tokens.isRedeemable(raw, TokenPurpose.PASSWORD_RESET)).isTrue();
        mockMvc.perform(get("/admin/users").with(user(adminPrincipal)))
                .andExpect(content().string(containsString("ana@example.com")))
                .andExpect(content().string(not(containsString(raw))));
    }

    @Test
    void aResetLinkIsRefusedForAnotherAdminAndForOneself() throws Exception {
        long second = account("second@example.com", UserRole.ADMIN);

        for (long target : new long[] {second, boss}) {
            mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                            .param("id", String.valueOf(target)))
                    .andExpect(redirectedUrl("/admin/users?selected=" + target))
                    .andExpect(flash().attribute("error", "admin.error.resetNotAllowed"));
        }

        assertThat(tokenCount()).isZero();
    }

    @Test
    void aResetLinkForAnUnknownUserIsNotFound() throws Exception {
        mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf()).param("id", "987654"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aNewResetLinkRevokesTheEarlierOneAndTheListCanRevokeIt() throws Exception {
        String first = rawTokenIn(mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString(), "reset");
        String second = rawTokenIn(mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString(), "reset");

        assertThat(tokens.isRedeemable(first, TokenPurpose.PASSWORD_RESET)).isFalse();
        assertThat(tokens.isRedeemable(second, TokenPurpose.PASSWORD_RESET)).isTrue();

        long id = jdbc.queryForObject("SELECT id FROM account_token WHERE revoked_at IS NULL", Long.class);
        mockMvc.perform(post("/admin/resets/revoke").with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(id)))
                .andExpect(redirectedUrl("/admin/users?selected=" + ana))
                .andExpect(flash().attribute("notice", "admin.resets.revokedNotice"));
        assertThat(tokens.isRedeemable(second, TokenPurpose.PASSWORD_RESET)).isFalse();
    }

    @Test
    void regeneratingAResetLinkShowsTheNewLinkOnceAndKillsTheOldOne() throws Exception {
        String first = rawTokenIn(mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString(), "reset");
        long id = jdbc.queryForObject("SELECT id FROM account_token", Long.class);

        MvcResult regenerated = mockMvc.perform(post("/admin/resets/regenerate").with(user(adminPrincipal))
                        .with(csrf()).param("id", String.valueOf(id)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(header().string("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate"))
                .andExpect(header().string("Pragma", "no-cache"))
                .andExpect(header().string("Expires", "0"))
                .andReturn();
        String second = rawTokenIn(regenerated.getResponse().getContentAsString(), "reset");

        assertThat(regenerated.getFlashMap().isEmpty()).as("no flash attribute").isTrue();
        assertThat(tokens.isRedeemable(first, TokenPurpose.PASSWORD_RESET)).isFalse();
        assertThat(tokens.isRedeemable(second, TokenPurpose.PASSWORD_RESET)).isTrue();
        mockMvc.perform(get("/admin/users").with(user(adminPrincipal)))
                .andExpect(content().string(containsString("ana@example.com")))
                .andExpect(content().string(not(containsString(second))));
    }

    @Test
    void regeneratingAResetLinkThatIsNoLongerPendingRedirectsWithTheNotPendingFlash() throws Exception {
        mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana)));
        long id = jdbc.queryForObject("SELECT id FROM account_token", Long.class);
        mockMvc.perform(post("/admin/resets/revoke").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(id)));

        for (String target : new String[] {String.valueOf(id), "987654"}) {
            mockMvc.perform(post("/admin/resets/regenerate").with(user(adminPrincipal)).with(csrf())
                            .param("id", target))
                    .andExpect(redirectedUrl("/admin/users"))
                    .andExpect(flash().attribute("error", "admin.resets.notPending"));
        }
        assertThat(tokenCount()).isEqualTo(1);
    }

    @Test
    void regeneratingAResetLinkForAUserDisabledMeanwhileIsRefusedAndKeepsTheOldLink() throws Exception {
        String first = rawTokenIn(mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString(), "reset");
        long id = jdbc.queryForObject("SELECT id FROM account_token", Long.class);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", ana);

        mockMvc.perform(post("/admin/resets/regenerate").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(id)))
                .andExpect(redirectedUrl("/admin/users?selected=" + ana))
                .andExpect(flash().attribute("error", "admin.error.resetDisabled"));

        assertThat(tokens.isRedeemable(first, TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(tokenCount()).isEqualTo(1);
    }

    // ---- isolation and hygiene ------------------------------------------------------------

    @Test
    void anAdminHasNoWayToOpenAnotherUsersFinancialRecords() throws Exception {
        Category groceries = categories.save(new Category(ana, "Supermercado", "supermercado"));
        Transaction secret = transactions.save(new Transaction(ana, TransactionType.EXPENSE, new BigDecimal("12.00"),
                "EUR", LocalDate.of(2026, 10, 5), "Ana-private-concept", groceries));

        // The finance app is off-limits to an admin account altogether: both requests are sent to /admin.
        mockMvc.perform(get("/transactions/{id}/edit", secret.getId()).with(user(adminPrincipal)))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
        mockMvc.perform(post("/transactions/{id}/delete", secret.getId()).with(user(adminPrincipal)).with(csrf()))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions", Integer.class)).isEqualTo(1);
    }

    @Test
    void noRawTokenReachesTheLogsEvenWithVerboseLoggingOn(CapturedOutput output) throws Exception {
        String invitation = rawTokenIn(mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                .param("label", "for Ana")).andReturn().getResponse().getContentAsString(), "register");
        String reset = rawTokenIn(mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString(), "reset");
        long invitationId = jdbc.queryForObject(
                "SELECT id FROM account_token WHERE purpose = 'INVITATION'", Long.class);
        long resetId = jdbc.queryForObject("SELECT id FROM account_token WHERE purpose = 'PASSWORD_RESET'", Long.class);
        String newInvitation = rawTokenIn(mockMvc.perform(post("/admin/invitations/regenerate")
                .with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(invitationId)))
                .andReturn().getResponse().getContentAsString(), "register");
        String newReset = rawTokenIn(mockMvc.perform(post("/admin/resets/regenerate")
                .with(user(adminPrincipal)).with(csrf()).param("id", String.valueOf(resetId)))
                .andReturn().getResponse().getContentAsString(), "reset");
        mockMvc.perform(get("/admin/invitations").with(user(adminPrincipal)));
        mockMvc.perform(get("/admin/users").with(user(adminPrincipal)));

        assertThat(output.getAll()).doesNotContain(invitation).doesNotContain(reset)
                .doesNotContain(newInvitation).doesNotContain(newReset);
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "it"})
    void everyAdminPageAndMessageIsTranslated(String language) throws Exception {
        account("ben@example.com", UserRole.USER);
        MockHttpSession session = new MockHttpSession();
        // The choice is remembered in the lang cookie, which MockMvc does not carry over by itself.
        jakarta.servlet.http.Cookie lang = mockMvc.perform(get("/admin/users").param("lang", language).session(session)
                .with(user(adminPrincipal))).andReturn().getResponse().getCookie("lang");
        assertThat(lang).isNotNull();
        mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()).session(session).cookie(lang)
                .param("label", "x"));

        contactRequest("Ben", Instant.parse("2026-10-12T09:00:00Z"));
        for (String page : new String[] {"/admin/users", "/admin/invitations", "/admin/activity", "/admin/requests"}) {
            String body = mockMvc.perform(get(page).session(session).cookie(lang).with(user(adminPrincipal)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(body).as("%s in %s has no missing message keys", page, language).doesNotContain("??");
        }
        String issued = mockMvc.perform(post("/admin/users/reset").with(user(adminPrincipal)).with(csrf())
                .session(session).cookie(lang).param("id", String.valueOf(ana))).andReturn().getResponse().getContentAsString();
        assertThat(issued).doesNotContain("??");
    }

    // ---- contact requests -------------------------------------------------------------------

    private String requestsPage(String... params) throws Exception {
        var get = get("/admin/requests").with(user(adminPrincipal));
        for (int i = 0; i < params.length; i += 2) {
            get = get.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(get).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void theListShowsTheOpenRequestsNewestFirstWithAPreviewAndTheNavigationCountsThem() throws Exception {
        long ana = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        contactRequest("Cora", Instant.parse("2026-10-14T09:00:00Z"));
        long ben = contactRequest("Ben", Instant.parse("2026-10-13T18:30:00Z"));
        jdbc.update("UPDATE contact_request SET handled_at = NOW() WHERE id = ?", ben);

        String body = requestsPage();

        // Sin responder is the default: the answered request is not listed; the others are, newest first.
        assertThat(body).contains("Wish of Ana", "Wish of Cora", "datetime=\"2026-10-12T09:00:00Z\"")
                .doesNotContain("Wish of Ben");
        assertThat(body.indexOf("Wish of Cora")).isLessThan(body.indexOf("Wish of Ana"));
        // Avatar initials, a "not answered" tag in words, and each row links to its detail.
        assertThat(body).contains(">A<", ">C<", "<span class=\"admin-tag admin-tag-open\">Sin responder</span>",
                "href=\"/admin/requests?selected=" + ana + "\"");
        // No selection: no detail, a hint instead.
        assertThat(body).doesNotContain("class=\"card admin-detail\"").contains("Elegí una solicitud");
        assertThat(body).containsPattern("<span class=\"pill admin-count\">2</span>");
        // The shell: one h1, the four sections in order, the current one marked.
        assertThat(count(body, "<h1")).isEqualTo(1);
        assertThat(body).containsPattern("(?s)/admin/requests\"\\s+aria-current=\"page\".*/admin/invitations.*"
                + "/admin/users.*/admin/activity");
    }

    @Test
    void theAllFilterListsEveryRequestIncludingTheAnsweredOnes() throws Exception {
        contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        long ben = contactRequest("Ben", Instant.parse("2026-10-13T18:30:00Z"));
        jdbc.update("UPDATE contact_request SET handled_at = NOW() WHERE id = ?", ben);

        String body = requestsPage("filter", "all");

        assertThat(body).contains("Wish of Ana", "Wish of Ben", "href=\"/admin/requests?filter=all&amp;selected=" + ben + "\"");
        // The answered one carries no dot.
        assertThat(body.substring(body.indexOf("Wish of Ben"), body.indexOf("Wish of Ana")))
                .doesNotContain("Sin responder");
        // An unknown filter value is the default one.
        assertThat(requestsPage("filter", "bogus")).contains("Wish of Ana").doesNotContain("Wish of Ben");
    }

    @Test
    void aSelectedRequestShowsItsDetailWithOneInviteActionAndASeparateDelete() throws Exception {
        long ana = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        long cora = contactRequest("Cora", Instant.parse("2026-10-14T09:00:00Z"));

        String body = requestsPage("selected", String.valueOf(ana));

        assertThat(body).contains("class=\"card admin-detail\"", "ana@example.org", "Otra app", "Fintonic",
                "Too many ads.\nAnd slow.", "Wish of Ana", "Marcar como respondida", "Borrar", "has-selection", "is-detail");
        assertThat(count(body, "button-primary")).isEqualTo(1);
        assertThat(body).containsPattern("<form class=\"admin-danger-zone\" action=\"/admin/requests/delete\" method=\"post\"\\s+"
                + "data-confirm=\"¿Borrar esta solicitud\\? No se puede deshacer.\"><input type=\"hidden\" name=\"_csrf\"");
        // The other request is still listed; only the selected row is marked as current.
        assertThat(body).contains("Wish of Cora");
        assertThat(body).containsPattern(currentRow("/admin/requests", ana))
                .doesNotContainPattern(currentRow("/admin/requests", cora));
        assertThat(count(body, "aria-current=\"true\"")).as("the selected row and the current filter").isEqualTo(2);
    }

    /** A table row marked as the current one whose link opens {@code ?selected=id} (with nothing else before it). */
    private static String currentRow(String path, long id) {
        return "<tr aria-current=\"true\">\\s*<td>\\s*<a class=\"admin-who\" href=\"" + Pattern.quote(path)
                + "\\?(?:[^\"]*&amp;)?selected=" + id + "\"";
    }

    @Test
    void anUnknownOrMalformedSelectionShowsThePlainListNotAnError() throws Exception {
        contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));

        for (String selected : new String[] {"999999", "abc", "-4", "0", "", "1e3", "99999999999999999999"}) {
            String body = requestsPage("selected", selected);
            assertThat(body).as("selected=%s", selected).contains("Wish of Ana")
                    .doesNotContain("class=\"card admin-detail\"").doesNotContain("has-selection");
        }
    }

    @Test
    void aSelectedRequestIsShownEvenWhenTheFilterHidesIt() throws Exception {
        long ben = contactRequest("Ben", Instant.parse("2026-10-13T18:30:00Z"));
        jdbc.update("UPDATE contact_request SET handled_at = NOW() WHERE id = ?", ben);

        String body = requestsPage("selected", String.valueOf(ben));

        assertThat(body).contains("class=\"card admin-detail\"", "Respondida", "Marcar como sin responder")
                .contains("No hay solicitudes sin responder.");
    }

    @Test
    void theDetailOffersTheInviteActionOfTheChosenChannel() throws Exception {
        long wa = contactRequest("Wanda", Instant.parse("2026-10-12T09:00:00Z"));
        jdbc.update("UPDATE contact_request SET contact = '+393331234567', contact_channel = 'WHATSAPP' WHERE id = ?", wa);
        long mail = contactRequest("Mila", Instant.parse("2026-10-13T09:00:00Z"));
        jdbc.update("UPDATE contact_request SET contact_channel = 'EMAIL' WHERE id = ?", mail);
        long old = contactRequest("Olga", Instant.parse("2026-10-14T09:00:00Z"));

        assertThat(requestsPage("selected", String.valueOf(wa))).contains("Invitar por WhatsApp")
                .doesNotContain("Invitar por mail");
        assertThat(requestsPage("selected", String.valueOf(mail))).contains("Invitar por mail")
                .doesNotContain("Invitar por WhatsApp");
        assertThat(requestsPage("selected", String.valueOf(old))).containsPattern(">\\s*Invitar\\s*</button>");
    }

    @Test
    void anAcceptedRequestHasNoInviteActionAndAnInvitedOneShowsItsCountdownInstead() throws Exception {
        long ana = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        long ben = contactRequest("Ben", Instant.parse("2026-10-13T09:00:00Z"));
        jdbc.update("INSERT INTO account_token (purpose, token_hash, created_by, created_at, expires_at, label)"
                + " VALUES ('INVITATION', 'hash-ana', ?, NOW(), DATEADD('HOUR', 20, NOW()), 'Ana')", boss);
        jdbc.update("UPDATE contact_request SET invitation_id = (SELECT id FROM account_token WHERE label = 'Ana')"
                + " WHERE id = ?", ana);

        String invited = requestsPage("selected", String.valueOf(ana));
        assertThat(invited).contains("Invitación enviada · vence en 19 h").doesNotContain("button-primary");

        jdbc.update("UPDATE account_token SET used_at = NOW() WHERE label = 'Ana'");
        String accepted = requestsPage("filter", "all", "selected", String.valueOf(ana));
        assertThat(accepted).contains("Invitación aceptada: ya tiene cuenta.", "Aceptada")
                .doesNotContain("button-primary").doesNotContain("Marcar como respondida");
        assertThat(requestsPage("selected", String.valueOf(ben))).contains("button-primary");
    }

    @Test
    void theNavigationShowsTheOpenRequestsAndTheAccountsOnEveryAdminPage() throws Exception {
        contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        long accounts = jdbc.queryForObject("SELECT COUNT(*) FROM users", Long.class);

        for (String page : new String[] {"/admin/users", "/admin/invitations", "/admin/activity", "/admin/requests"}) {
            String body = mockMvc.perform(get(page).with(user(adminPrincipal))).andReturn().getResponse()
                    .getContentAsString();
            assertThat(body).as(page).containsPattern("<span class=\"pill admin-count\">1</span>")
                    .containsPattern("<span class=\"admin-count-plain\"[^>]*>" + accounts + "</span>");
            assertThat(count(body, "aria-current=\"page\"")).as(page).isEqualTo(1);
        }
    }

    @Test
    void withNoOpenRequestsTheNavigationShowsNoRequestCount() throws Exception {
        String body = requestsPage();
        assertThat(body).contains("No hay solicitudes sin responder.").doesNotContain("pill admin-count");
        assertThat(requestsPage("filter", "all")).contains("Todavía no hay solicitudes.");
    }

    @Test
    void nobodyButTheAdminSeesARequestThroughTheListOrTheSelection() throws Exception {
        long request = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        for (String[] params : new String[][] {{}, {"selected", String.valueOf(request)}, {"filter", "all"}}) {
            var normal = get("/admin/requests").with(user(TestUsers.principal(ana)));
            var anonymous = get("/admin/requests");
            for (int i = 0; i < params.length; i += 2) {
                normal = normal.param(params[i], params[i + 1]);
                anonymous = anonymous.param(params[i], params[i + 1]);
            }
            String body = mockMvc.perform(normal).andExpect(status().isNotFound()).andReturn().getResponse()
                    .getContentAsString();
            assertThat(body).doesNotContain("Wish of Ana");
            mockMvc.perform(anonymous).andExpect(status().isNotFound());
        }
    }

    @Test
    void markingARequestAnsweredTogglesItAndRedirectsWithANotice() throws Exception {
        long request = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));

        mockMvc.perform(post("/admin/requests/handled").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(request)))
                .andExpect(redirectedUrl("/admin/requests?selected=" + request))
                .andExpect(flash().attribute("notice", "admin.requests.handledNotice"));
        assertThat(jdbc.queryForObject("SELECT handled_at IS NOT NULL FROM contact_request", Boolean.class)).isTrue();

        mockMvc.perform(post("/admin/requests/handled").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(request)))
                .andExpect(flash().attribute("notice", "admin.requests.openNotice"));
        assertThat(jdbc.queryForObject("SELECT handled_at IS NULL FROM contact_request", Boolean.class)).isTrue();
    }

    @Test
    void theFilterSurvivesAnActionOnARequest() throws Exception {
        long request = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));

        mockMvc.perform(post("/admin/requests/handled").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(request)).param("filter", "all"))
                .andExpect(redirectedUrl("/admin/requests?filter=all&selected=" + request));
        mockMvc.perform(post("/admin/requests/delete").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(request)).param("filter", "all"))
                .andExpect(redirectedUrl("/admin/requests?filter=all"));
        // Anything but "all" is the default filter, so it never reaches the redirect.
        mockMvc.perform(post("/admin/requests/handled").with(user(adminPrincipal)).with(csrf())
                        .param("id", "999999").param("filter", "//evil.example"))
                .andExpect(redirectedUrl("/admin/requests"));
    }

    @Test
    void deletingARequestRemovesItForGood() throws Exception {
        long request = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        contactRequest("Ben", Instant.parse("2026-10-13T09:00:00Z"));

        mockMvc.perform(post("/admin/requests/delete").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(request)))
                .andExpect(redirectedUrl("/admin/requests"))
                .andExpect(flash().attribute("notice", "admin.requests.deletedNotice"));

        assertThat(jdbc.queryForList("SELECT name FROM contact_request", String.class)).containsExactly("Ben");
    }

    @Test
    void anUnknownRequestGetsTheNotFoundFlash() throws Exception {
        for (String path : new String[] {"/admin/requests/handled", "/admin/requests/delete"}) {
            mockMvc.perform(post(path).with(user(adminPrincipal)).with(csrf()).param("id", "999999"))
                    .andExpect(redirectedUrl("/admin/requests"))
                    .andExpect(flash().attribute("error", "admin.requests.notFound"));
        }
    }

    @Test
    void nobodyButTheAdminCanTouchARequest() throws Exception {
        long request = contactRequest("Ana", Instant.parse("2026-10-12T09:00:00Z"));
        for (String path : new String[] {"/admin/requests/handled", "/admin/requests/delete"}) {
            mockMvc.perform(post(path).with(csrf()).param("id", String.valueOf(request)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(post(path).with(user(TestUsers.principal(ana))).with(csrf())
                    .param("id", String.valueOf(request))).andExpect(status().isNotFound());
            mockMvc.perform(post(path).with(user(adminPrincipal)).param("id", String.valueOf(request)))
                    .andExpect(status().isForbidden());
        }
        assertThat(contactRequestCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT handled_at IS NULL FROM contact_request", Boolean.class)).isTrue();
    }

    // ---- requests table: counts, search and selection ----------------------------------------

    private static String requestFilter(String query, String label, long count) {
        return "href=\"/admin/requests" + query + "\"[^>]*>\\s*<span>" + label
                + "</span>\\s*<span class=\"admin-count-plain\">" + count + "</span>";
    }

    /** The search box of a list screen is a plain search, never an email field a password manager would fill. */
    private static void assertPlainSearch(String body, String inputId, String action) {
        Matcher input = Pattern.compile("<input id=\"" + inputId + "\"[^>]*>").matcher(body);
        assertThat(input.find()).as("the %s field", inputId).isTrue();
        assertThat(input.group()).contains("type=\"search\"", "name=\"q\"", "autocomplete=\"off\"", "data-1p-ignore",
                "data-lpignore=\"true\"", "data-bwignore").doesNotContain("type=\"email\"");
        Matcher label = Pattern.compile("<label [^>]*for=\"" + inputId + "\"[^>]*>([^<]*)</label>").matcher(body);
        assertThat(label.find()).isTrue();
        assertThat(label.group(1).strip()).isNotEmpty().doesNotContainIgnoringCase("mail")
                .doesNotContainIgnoringCase("correo");
        assertThat(body).containsPattern("<form [^>]*action=\"" + action + "\"[^>]*method=\"get\"[^>]*role=\"search\"");
    }

    private static void assertNoInlineStyleOrScript(String body) {
        assertThat(body).doesNotContainPattern("\\sstyle=").doesNotContainPattern("\\son[a-z]+=\"")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>");
    }

    @Test
    void theRequestFiltersCountWhatTheyListAndTheCountsFollowTheSearch() throws Exception {
        Instant now = clock.instant();
        contactRequest("Ana", now.minusSeconds(3_600));
        long ben = contactRequest("Ben", now.minusSeconds(7_200));
        jdbc.update("UPDATE contact_request SET handled_at = NOW() WHERE id = ?", ben);
        contactRequest("Cora", now.minusSeconds(60));

        String open = requestsPage();
        assertThat(open).containsPattern(requestFilter("", "Sin responder", 2))
                .containsPattern(requestFilter("\\?filter=all", "Todas", 3))
                .containsPattern("<a class=\"admin-segmented-option\" href=\"/admin/requests\"\\s+aria-current=\"true\"")
                .contains(">Ana<", ">Cora<").doesNotContain(">Ben<");
        assertThat(requestsPage("filter", "all")).contains(">Ana<", ">Ben<", ">Cora<")
                .containsPattern("href=\"/admin/requests\\?filter=all\"\\s+aria-current=\"true\"");

        // The name, case-insensitively, or a fragment of the contact; the counts are those of the search.
        String byName = requestsPage("q", "CORA");
        assertThat(byName).contains(">Cora<").doesNotContain(">Ana<")
                .containsPattern(requestFilter("\\?q=CORA", "Sin responder", 1))
                .containsPattern(requestFilter("\\?filter=all&amp;q=CORA", "Todas", 1));
        assertThat(requestsPage("filter", "all", "q", "ben@example")).contains(">Ben<").doesNotContain(">Ana<", ">Cora<");
        assertThat(requestsPage("q", "ben@example")).contains("Ninguna solicitud coincide con la búsqueda.")
                .containsPattern(requestFilter("\\?q=ben%40example", "Sin responder", 0))
                .containsPattern(requestFilter("\\?filter=all&amp;q=ben%40example", "Todas", 1));
        assertThat(requestsPage("q", "nobody")).contains("Ninguna solicitud coincide con la búsqueda.")
                .doesNotContain("No hay solicitudes sin responder.");
    }

    @Test
    void theRequestSearchIsNotAnEmailFieldForPasswordManagers() throws Exception {
        assertPlainSearch(requestsPage(), "requestSearch", "/admin/requests");
        // The filter travels with the search, and the search shows a way back to the whole list.
        String narrowed = requestsPage("filter", "all", "q", "ana");
        assertThat(narrowed).contains("<input type=\"hidden\" name=\"filter\" value=\"all\"/>")
                .contains("href=\"/admin/requests?filter=all\"");
    }

    @Test
    void theRowLinksAndTheActionsKeepTheFilterAndTheSearch() throws Exception {
        long ana = contactRequest("Ana", clock.instant().minusSeconds(60));

        String body = requestsPage("filter", "all", "q", "ana@ex", "selected", String.valueOf(ana));
        assertThat(body).containsPattern(currentRow("/admin/requests", ana))
                .contains("href=\"/admin/requests?filter=all&amp;q=ana%40ex&amp;selected=" + ana + "\"");
        String detail = body.substring(body.indexOf("id=\"requestDetailHeading\""));
        assertThat(count(detail, "name=\"q\" value=\"ana@ex\"")).as("every action form").isEqualTo(3);
        assertThat(count(detail, "name=\"filter\" value=\"all\"")).isEqualTo(3);

        mockMvc.perform(post("/admin/requests/handled").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)).param("filter", "all").param("q", "ana@ex"))
                .andExpect(redirectedUrl("/admin/requests?filter=all&q=ana%40ex&selected=" + ana));
        mockMvc.perform(post("/admin/requests/delete").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)).param("q", "ana@ex"))
                .andExpect(redirectedUrl("/admin/requests?q=ana%40ex"));
    }

    @Test
    void withTheDefaultFilterAnActionRedirectsToExactlyTheSelectedRequest() throws Exception {
        long ana = contactRequest("Ana", clock.instant().minusSeconds(60));

        // A blank search and an unknown filter are the defaults: nothing but the selection travels.
        MvcResult result = mockMvc.perform(post("/admin/requests/handled").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(ana)).param("filter", "open").param("q", "   "))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat(result.getResponse().getRedirectedUrl()).matches("/admin/requests\\?selected=\\d+$")
                .isEqualTo("/admin/requests?selected=" + ana);
    }

    @Test
    void aRequestTheSearchLeavesOutStillOpensWithItsDetail() throws Exception {
        long ana = contactRequest("Ana", clock.instant().minusSeconds(60));

        String body = requestsPage("q", "nobody", "selected", String.valueOf(ana));

        assertThat(body).containsPattern("<section class=\"admin-pane-detail\"\\s+aria-labelledby=\"requestDetailHeading\">")
                .containsPattern("<h2 id=\"requestDetailHeading\"[^>]*>Ana</h2>")
                .contains("Ninguna solicitud coincide con la búsqueda.", "is-detail")
                .doesNotContain("<tr aria-current");
        for (String selected : new String[] {"abc", "-1", "0", "987654", ""}) {
            assertThat(requestsPage("selected", selected)).as("selected=%s", selected)
                    .doesNotContain("id=\"requestDetailHeading\"").doesNotContain("<tr aria-current")
                    .contains("Elegí una solicitud de la lista para verla.");
        }
    }

    @Test
    void theRequestsScreenHasNoInlineStyleOrScript() throws Exception {
        long ana = contactRequest("Ana", clock.instant().minusSeconds(60));
        String invited = mockMvc.perform(post("/admin/requests/invite").with(user(adminPrincipal)).with(csrf())
                .param("id", String.valueOf(ana))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(invited).contains("id=\"issuedLink\"");

        for (String body : new String[] {requestsPage(), requestsPage("selected", String.valueOf(ana)), invited}) {
            assertNoInlineStyleOrScript(body);
        }
    }

    // ---- invitations table: history, search, selection and the create panel ---------------------

    /** An invitation row written directly, with times relative to the application clock. */
    private long invitation(String label, java.time.Duration age, java.time.Duration expiresIn, boolean used,
                            boolean revoked) {
        Instant now = clock.instant();
        Instant created = now.minus(age);
        jdbc.update("INSERT INTO account_token (purpose, token_hash, created_by, created_at, expires_at, label, used_at,"
                        + " revoked_at) VALUES ('INVITATION', ?, ?, ?, ?, ?, ?, ?)",
                "hash-" + label, boss, java.sql.Timestamp.from(created), java.sql.Timestamp.from(now.plus(expiresIn)),
                label, used ? java.sql.Timestamp.from(now.minusSeconds(60)) : null,
                revoked ? java.sql.Timestamp.from(now.minusSeconds(60)) : null);
        return jdbc.queryForObject("SELECT id FROM account_token WHERE label = ?", Long.class, label);
    }

    private String invitationsPage(String... params) throws Exception {
        var get = get("/admin/invitations").with(user(adminPrincipal));
        for (int i = 0; i < params.length; i += 2) {
            get = get.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(get).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String invitationFilter(String query, String label, long count) {
        return "href=\"/admin/invitations" + query + "\"[^>]*>\\s*<span>" + label
                + "</span>\\s*<span class=\"admin-count-plain\">" + count + "</span>";
    }

    private static String tag(String modifier, String text) {
        return "<span class=\"admin-tag admin-tag-" + modifier + "\">" + text + "</span>";
    }

    @Test
    void theInvitationFiltersListThePendingOnesOrTheWholeHistoryWithItsStatuses() throws Exception {
        java.time.Duration day = java.time.Duration.ofDays(1);
        invitation("Pending Pia", java.time.Duration.ofHours(1), day, false, false);
        invitation("Accepted Alba", day.multipliedBy(3), day, true, false);
        invitation("Revoked Rita", day.multipliedBy(2), day, false, true);
        invitation("Expired Eva", day.multipliedBy(4), java.time.Duration.ofHours(-1), false, false);

        String pending = invitationsPage();
        assertThat(pending).containsPattern(invitationFilter("", "Vigentes", 1))
                .containsPattern(invitationFilter("\\?filter=all", "Todas", 4))
                .contains("Pending Pia", tag("pending", "Vigente"))
                .doesNotContain("Accepted Alba", "Revoked Rita", "Expired Eva");

        String all = invitationsPage("filter", "all");
        assertThat(all).contains(tag("pending", "Vigente"), tag("accepted", "Aceptada"), tag("revoked", "Revocada"),
                tag("expired", "Vencida"));
        // Newest first, each row with its own status.
        assertThat(all).containsPattern("(?s)Pending Pia.*" + Pattern.quote(tag("pending", "Vigente"))
                + ".*Revoked Rita.*" + Pattern.quote(tag("revoked", "Revocada"))
                + ".*Accepted Alba.*" + Pattern.quote(tag("accepted", "Aceptada"))
                + ".*Expired Eva.*" + Pattern.quote(tag("expired", "Vencida")));
        assertThat(invitationsPage("filter", "bogus")).doesNotContain("Expired Eva");
    }

    @Test
    void theInvitationSearchMatchesTheNoteAndIsNotAnEmailField() throws Exception {
        java.time.Duration day = java.time.Duration.ofDays(1);
        invitation("Tía Mía", java.time.Duration.ofHours(1), day, false, false);
        invitation("Tío Leo", java.time.Duration.ofHours(2), day, false, true);

        String body = invitationsPage("q", "TÍA");
        assertPlainSearch(body, "invitationSearch", "/admin/invitations");
        assertThat(body).contains("Tía Mía").doesNotContain("Tío Leo")
                .containsPattern(invitationFilter("\\?q=T%C3%8DA", "Vigentes", 1))
                .containsPattern(invitationFilter("\\?filter=all&amp;q=T%C3%8DA", "Todas", 1));
        assertThat(invitationsPage("filter", "all", "q", "leo")).contains("Tío Leo").doesNotContain("Tía Mía");
        assertThat(invitationsPage("q", "nobody")).contains("Ninguna invitación coincide con la búsqueda.");
        assertThat(invitationsPage("filter", "all", "q", "í"))
                .contains("href=\"/admin/invitations?filter=all&amp;q=%C3%AD&amp;selected=");
    }

    @Test
    void aSelectedInvitationOpensARegionNamedAfterItsNoteWithItsActions() throws Exception {
        java.time.Duration day = java.time.Duration.ofDays(1);
        long pia = invitation("Pending Pia", java.time.Duration.ofHours(1), day, false, false);

        String body = invitationsPage("selected", String.valueOf(pia));

        assertThat(body).containsPattern("<section class=\"admin-pane-detail\"\\s+aria-labelledby=\"invitationDetailHeading\">")
                .containsPattern("<h2 id=\"invitationDetailHeading\"[^>]*>Pending Pia</h2>")
                .containsPattern(currentRow("/admin/invitations", pia))
                .contains("class=\"admin-shell is-detail\"", "has-selection")
                .doesNotContain("id=\"createInvitationHeading\"").doesNotContain("for=\"label\"");
        assertThat(count(body, "button-primary")).isEqualTo(1);
        assertThat(body).containsPattern("<form action=\"/admin/invitations/regenerate\" method=\"post\"\\s+"
                        + "data-confirm=\"[^\"]+\">")
                .containsPattern("<form class=\"admin-danger-zone admin-danger-row\" action=\"/admin/invitations/revoke\""
                        + " method=\"post\"\\s+data-confirm=\"¿Revocar esta invitación\\?\">");
    }

    @Test
    void anInvitationTheFilterLeavesOutStillOpensAndOnlyAPendingOneHasActions() throws Exception {
        java.time.Duration day = java.time.Duration.ofDays(1);
        invitation("Pending Pia", java.time.Duration.ofHours(1), day, false, false);
        long rita = invitation("Revoked Rita", day, day, false, true);
        long eva = invitation("Expired Eva", day.multipliedBy(4), java.time.Duration.ofHours(-1), false, false);
        jdbc.update("UPDATE account_token SET label = NULL WHERE id = ?", eva);

        String revoked = invitationsPage("selected", String.valueOf(rita));
        assertThat(revoked).containsPattern("<h2 id=\"invitationDetailHeading\"[^>]*>Revoked Rita</h2>")
                .contains(tag("revoked", "Revocada"))
                .doesNotContain("action=\"/admin/invitations/regenerate\"")
                .doesNotContain("action=\"/admin/invitations/revoke\"").doesNotContain("<tr aria-current");
        String list = revoked.substring(0, revoked.indexOf("id=\"invitationDetailHeading\""));
        assertThat(list).as("the filtered list itself still leaves it out").doesNotContain("Revoked Rita")
                .contains("Pending Pia");

        // Without a note the region is named after the invitation's number.
        assertThat(invitationsPage("filter", "all", "selected", String.valueOf(eva)))
                .containsPattern("<h2 id=\"invitationDetailHeading\"[^>]*>Invitación #" + eva + "</h2>")
                .contains(tag("expired", "Vencida")).doesNotContain("action=\"/admin/invitations/revoke\"");
    }

    @Test
    void anInvalidSelectionShowsTheCreateFormInThePanel() throws Exception {
        long reset = tokens.issuePasswordReset(boss, ana).id();

        for (String selected : new String[] {"abc", "-1", "0", "987654", "", String.valueOf(reset)}) {
            String body = invitationsPage("selected", selected);
            assertThat(body).as("selected=%s", selected).doesNotContain("id=\"invitationDetailHeading\"")
                    .doesNotContain("<tr aria-current").doesNotContain("class=\"admin-shell is-detail\"")
                    .containsPattern("<section class=\"admin-pane-detail\"\\s+aria-labelledby=\"createInvitationHeading\">")
                    .contains("<label class=\"field-label\" for=\"label\">Nota privada (opcional)</label>", "Crear invitación");
        }
        // The create form is the panel itself, which a phone shows above the table (CSS, no script).
        assertThat(invitationsPage()).contains("admin-split admin-split-wide admin-split-create\"");
    }

    @Test
    void aNewInvitationLinkIsShownOnlyInThePostResponseInsideItsOwnPanel() throws Exception {
        invitation("Older Olga", java.time.Duration.ofHours(1), java.time.Duration.ofDays(1), false, false);

        MvcResult created = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                        .param("label", "for Ana").param("filter", "all").param("q", "for"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andReturn();
        String body = created.getResponse().getContentAsString();
        String raw = rawTokenIn(body, "register");
        long id = jdbc.queryForObject("SELECT id FROM account_token WHERE label = 'for Ana'", Long.class);

        assertThat(created.getFlashMap().isEmpty()).as("no flash attribute").isTrue();
        assertThat(created.getResponse().getRedirectedUrl()).isNull();
        int detail = body.indexOf("<h2 id=\"invitationDetailHeading\"");
        assertThat(detail).as("the new invitation's detail is open").isPositive();
        assertThat(body.substring(detail)).startsWith("<h2 id=\"invitationDetailHeading\" class=\"admin-detail-title\">for Ana");
        assertThat(body.indexOf(raw)).as("the link sits in the right panel, not above the table").isGreaterThan(detail);
        assertThat(body).containsPattern(currentRow("/admin/invitations", id))
                .containsPattern("<label class=\"field-label\" for=\"issuedLink\">Enlace</label>")
                .contains("data-share-url=\"/admin/invitations/" + id + "/shared\"")
                .doesNotContain("Older Olga");
        assertThat(Pattern.compile("(href|action)=\"[^\"]*\"").matcher(body).results().map(java.util.regex.MatchResult::group))
                .as("only the WhatsApp share link carries it, by design")
                .noneMatch(attribute -> attribute.contains(raw) && !attribute.startsWith("href=\"https://wa.me/"));
        assertThat(invitationsPage("selected", String.valueOf(id))).doesNotContain(raw).doesNotContain("id=\"issuedLink\"");
    }

    @Test
    void aRegeneratedLinkOpensTheNewInvitationsPanel() throws Exception {
        mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf()).param("label", "for Ana"));
        long old = jdbc.queryForObject("SELECT id FROM account_token", Long.class);

        MvcResult regenerated = mockMvc.perform(post("/admin/invitations/regenerate").with(user(adminPrincipal))
                        .with(csrf()).param("id", String.valueOf(old)))
                .andExpect(status().isOk()).andExpect(header().doesNotExist("Location")).andReturn();
        String body = regenerated.getResponse().getContentAsString();
        String raw = rawTokenIn(body, "register");
        long fresh = jdbc.queryForObject("SELECT id FROM account_token WHERE revoked_at IS NULL", Long.class);

        assertThat(fresh).isNotEqualTo(old);
        assertThat(body).containsPattern(currentRow("/admin/invitations", fresh))
                .contains("data-share-url=\"/admin/invitations/" + fresh + "/shared\"");
        assertThat(body.indexOf(raw)).isGreaterThan(body.indexOf("<h2 id=\"invitationDetailHeading\""));
        assertThat(regenerated.getFlashMap().isEmpty()).isTrue();
    }

    @Test
    void theInvitationActionsComeBackToTheSameFilterAndSearch() throws Exception {
        long pia = invitation("Pending Pia", java.time.Duration.ofHours(1), java.time.Duration.ofDays(1), false, false);

        String body = invitationsPage("filter", "all", "q", "pia", "selected", String.valueOf(pia));
        String detail = body.substring(body.indexOf("id=\"invitationDetailHeading\""));
        assertThat(count(detail, "name=\"q\" value=\"pia\"")).as("regenerate and revoke").isEqualTo(2);
        assertThat(count(detail, "name=\"filter\" value=\"all\"")).isEqualTo(2);

        mockMvc.perform(post("/admin/invitations/revoke").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(pia)).param("filter", "all").param("q", "pia"))
                .andExpect(redirectedUrl("/admin/invitations?filter=all&q=pia&selected=" + pia));
        mockMvc.perform(post("/admin/invitations/regenerate").with(user(adminPrincipal)).with(csrf())
                        .param("id", String.valueOf(pia)).param("q", "pia"))
                .andExpect(redirectedUrl("/admin/invitations?q=pia"))
                .andExpect(flash().attribute("error", "admin.invitations.notPending"));
    }

    @Test
    void theInvitationsScreenHasNoInlineStyleOrScript() throws Exception {
        long pia = invitation("Pending Pia", java.time.Duration.ofHours(1), java.time.Duration.ofDays(1), false, false);
        String created = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                .param("label", "x")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(created).contains("id=\"issuedLink\"");
        String tooLong = mockMvc.perform(post("/admin/invitations").with(user(adminPrincipal)).with(csrf())
                .param("label", "x".repeat(101))).andExpect(status().isBadRequest()).andReturn().getResponse()
                .getContentAsString();
        assertThat(tooLong).contains("La nota es demasiado larga").contains("id=\"createInvitationHeading\"");

        for (String body : new String[] {invitationsPage(), invitationsPage("filter", "all"),
                invitationsPage("selected", String.valueOf(pia)), created, tooLong}) {
            assertNoInlineStyleOrScript(body);
        }
    }
}
