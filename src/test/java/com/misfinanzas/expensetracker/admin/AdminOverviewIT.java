package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin home through the real security chain and database: the KPI numbers and their deltas, the range switch,
 * the conversion placeholder, the funnel, the attention list and the weekly chart, all from seeded accounts, tokens
 * and requests. The seed is relative to "now" with margins of days, so the real clock cannot move a row across a
 * boundary.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:AdminOverviewIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.public-base-url=https://finanzas.example.org"})
@AutoConfigureMockMvc
class AdminOverviewIT {

    private static final Pattern WEEKLY = Pattern.compile("aria-label=\"Altas por semana[^:]*: ([0-9, ]+)\"");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    private final Instant now = Instant.now();
    private long boss;
    private long u1;
    private long u2;
    private long u5;
    private AppUserPrincipal adminPrincipal;
    private long hashCounter;

    @BeforeEach
    void seed() {
        cleanUp();
        boss = account("boss@example.com", UserRole.ADMIN, 300, 1);
        u1 = account("u1@example.com", UserRole.USER, 5, 2);
        u2 = account("u2@example.com", UserRole.USER, 10, null);
        account("u3@example.com", UserRole.USER, 40, 35);
        account("u4@example.com", UserRole.USER, 100, 20);
        u5 = account("u5@example.com", UserRole.USER, 100, null);
        long u6 = account("u6@example.com", UserRole.USER, 100, 1);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", u6);
        adminPrincipal = new AppUserPrincipal(boss, "boss@example.com", "{noop}unused", UserRole.ADMIN, true);

        // Contact requests: two open inside 30 days, one older.
        contactRequest("Ana", 3);
        contactRequest("Ben", 20);
        contactRequest("Old", 50);

        // Invitations: a used one (10 d ago), a revoked one (20 d), a pending one expiring in a day, an old used one.
        invitation(10, false, now.minus(Duration.ofDays(9)), null);
        invitation(20, false, null, now.minus(Duration.ofDays(19)));
        invitation(1, true, null, null);
        invitation(50, false, now.minus(Duration.ofDays(49)), null);

        // A pending password-reset link for u1, expiring within the hour.
        jdbc.update("INSERT INTO account_token (purpose, token_hash, user_id, created_by, created_at, expires_at)"
                        + " VALUES ('PASSWORD_RESET', ?, ?, ?, ?, ?)", hash(), u1, boss,
                Timestamp.from(now.minus(Duration.ofMinutes(30))), Timestamp.from(now.plus(Duration.ofMinutes(30))));

        jdbc.update("INSERT INTO account_audit (actor_user_id, target_user_id, action, created_at)"
                + " VALUES (?, ?, 'USER_DISABLED', ?)", boss, u6, Timestamp.from(now.minus(Duration.ofHours(2))));
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM contact_request");
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM users");
    }

    private long account(String email, UserRole role, int createdDaysAgo, Integer loginDaysAgo) {
        long id = users.saveAndFlush(new User(email, "$2a$10$secret-hash-marker", role,
                now.minus(Duration.ofDays(createdDaysAgo)))).getId();
        if (loginDaysAgo != null) {
            users.recordLogin(id, now.minus(Duration.ofDays(loginDaysAgo)));
        }
        return id;
    }

    private String hash() {
        return String.format("%064d", ++hashCounter);
    }

    /**
     * An invitation created {@code createdDaysAgo} ago, labelled "Note N". A pending one expires in 24 hours; any
     * other expired two days after it was created and is, or is not, used or revoked as given.
     */
    private void invitation(int createdDaysAgo, boolean pending, Instant usedAt, Instant revokedAt) {
        Instant created = now.minus(Duration.ofDays(createdDaysAgo));
        Instant expires = pending ? now.plus(Duration.ofHours(24)) : created.plus(Duration.ofDays(2));
        jdbc.update("INSERT INTO account_token (purpose, token_hash, created_by, label, created_at, expires_at, used_at,"
                        + " revoked_at) VALUES ('INVITATION', ?, ?, ?, ?, ?, ?, ?)", hash(), boss, "Note " + createdDaysAgo,
                Timestamp.from(created), Timestamp.from(expires), usedAt == null ? null : Timestamp.from(usedAt),
                revokedAt == null ? null : Timestamp.from(revokedAt));
    }

    private long contactRequest(String name, int daysAgo) {
        jdbc.update("INSERT INTO contact_request (name, contact, contact_channel, current_methods, other_app, wish,"
                        + " locale, created_at) VALUES (?, ?, 'EMAIL', 'OTHER_APP', 'app', 'wish', 'es', ?)", name,
                name.toLowerCase() + "@example.org", Timestamp.from(now.minus(Duration.ofDays(daysAgo))));
        return jdbc.queryForObject("SELECT id FROM contact_request WHERE name = ?", Long.class, name);
    }

    private String home(String query) throws Exception {
        return mockMvc.perform(get("/admin" + query).with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String kpi(String body, String labelKey) {
        // The phone block comes first and repeats a few labels: look in the wide overview only.
        int at = body.indexOf(labelKey, body.indexOf("admin-home-wide"));
        assertThat(at).as(labelKey).isNotNegative();
        return body.substring(at, body.indexOf("</section>", at));
    }

    @Test
    void thirtyDaysIsTheDefaultAndTheKpisAndTheirDeltasAreRight() throws Exception {
        String body = home("");

        // Active normal accounts (enabled, last login in 30 d): u1, u4 = 2 (the admin is not counted), out of the
        // 5 enabled normal accounts; no delta, because only the last login is stored.
        assertThat(kpi(body, "Usuarios activos")).contains(">2<").contains("de 5 cuentas").doesNotContain("vs.");
        // New accounts in 30 d: u1, u2 = 2; the 30 d before: u3 = 1.
        assertThat(kpi(body, "Altas nuevas")).contains(">2<").contains("▲ 1 vs. 30 d previos");
        // Invitations created in 30 d: used, revoked and pending; the pending one is left out: 1 of 2 settled.
        assertThat(kpi(body, "Conversión de invitaciones")).contains(">50%<").contains("1 de 2 resueltas");
        // Enabled USER accounts that never entered or not for 30 d: u2, u3, u5 (u6 is disabled, boss is an admin).
        assertThat(kpi(body, "Sin entrar hace 30 d")).contains(">3<").contains("Revisar");
        assertThat(body).containsPattern("href=\"/admin\\?range=30\"\\s+aria-current=\"true\"")
                .doesNotContainPattern("range=7\"\\s+aria-current").doesNotContainPattern("range=90\"\\s+aria-current");
    }

    @Test
    void theRangeSwitchChangesTheWindowAndAnythingInvalidFallsBackToThirtyDays() throws Exception {
        String week = home("?range=7");
        // 7 d: active u1 = 1 (the admin is not counted); new u1 = 1 against u2 = 1: no change.
        assertThat(kpi(week, "Usuarios activos")).contains(">1<").contains("de 5 cuentas");
        assertThat(kpi(week, "Altas nuevas")).contains(">1<").contains("Igual que los 7 d previos");
        // The only invitation of the last 7 d is still pending: nothing settled, so no percentage.
        assertThat(kpi(week, "Conversión de invitaciones")).contains(">—<").contains("Sin invitaciones en el período");
        assertThat(week).containsPattern("href=\"/admin\\?range=7\"\\s+aria-current=\"true\"");

        String quarter = home("?range=90");
        assertThat(kpi(quarter, "Altas nuevas")).contains(">3<");
        assertThat(kpi(quarter, "Conversión de invitaciones")).contains(">67%<").contains("2 de 3 resueltas");
        assertThat(quarter).containsPattern("href=\"/admin\\?range=90\"\\s+aria-current=\"true\"");

        for (String invalid : new String[] {"?range=45", "?range=abc", "?range=", "?range=-7", "?range=7;30"}) {
            assertThat(home(invalid)).as(invalid).containsPattern("href=\"/admin\\?range=30\"\\s+aria-current=\"true\"")
                    .contains("vs. 30 d previos");
        }
    }

    @Test
    void conversionShowsADashWhenNoInvitationWasCreatedInTheRange() throws Exception {
        jdbc.update("DELETE FROM account_token WHERE purpose = 'INVITATION'");

        String body = home("");

        assertThat(kpi(body, "Conversión de invitaciones")).contains(">—<").contains("Sin invitaciones en el período")
                .doesNotContain("%");
    }

    @Test
    void theFunnelCountsTheRequestsInvitationsAccountsAndFirstLogins() throws Exception {
        String funnel = kpi(home(""), "Embudo de alta");

        assertThat(funnel).containsPattern("(?s)Solicitudes.*?admin-funnel-n\">2<")
                .containsPattern("(?s)Invitaciones enviadas.*?admin-funnel-n\">3<")
                .containsPattern("(?s)Cuentas creadas.*?admin-funnel-n\">2<")
                .containsPattern("(?s)Entraron al menos una vez.*?admin-funnel-n\">1<");
        // Bars are SVG geometry attributes, never styles (strict CSP); the biggest step fills the track.
        assertThat(funnel).contains("width=\"100%\"").contains("width=\"67%\"").doesNotContain("style=");
        assertThat(funnel).doesNotContain("Volvieron");
    }

    @Test
    void attentionListsOpenRequestsExpiringInvitationsAndPendingResetsWithTheirLinks() throws Exception {
        String body = home("");
        String attention = kpi(body, "Requiere tu atención");

        long ana = jdbc.queryForObject("SELECT id FROM contact_request WHERE name = 'Ana'", Long.class);
        assertThat(attention).contains("5 pendientes", "Ana pidió acceso", "Ben pidió acceso", "Old pidió acceso",
                        "href=\"/admin/requests?selected=" + ana + "\"", "Vence la invitación de Note 1",
                        "href=\"/admin/invitations\"", "Enlace de contraseña para u1@example.com",
                        "href=\"/admin/users\"")
                .doesNotContain("Note 10");
        assertThat(attention.indexOf("Ana pidió acceso")).isLessThan(attention.indexOf("Ben pidió acceso"));
    }

    @Test
    void withNothingPendingTheAttentionListSaysSo() throws Exception {
        jdbc.update("DELETE FROM contact_request");
        jdbc.update("DELETE FROM account_token");

        assertThat(kpi(home(""), "Requiere tu atención")).contains("No hay nada pendiente.");
    }

    @Test
    void theWeeklyChartIsAnAccessibleSvgWithoutStylesAndCountsTheRecentSignUps() throws Exception {
        String body = home("");

        Matcher labels = WEEKLY.matcher(body);
        assertThat(labels.find()).isTrue();
        String[] counts = labels.group(1).split(", ");
        assertThat(counts).hasSize(12);
        // u1, u2 and u3 (40 d ago) were created inside the 12 weeks; the rest, earlier.
        assertThat(java.util.Arrays.stream(counts).mapToInt(Integer::parseInt).sum()).isEqualTo(3);
        assertThat(body).containsPattern("<svg class=\"admin-bars\"[^>]*role=\"img\"");
        assertThat(body).doesNotContain(" style=");
        assertThat(body).contains("Cuenta desactivada", "href=\"/admin/activity\"");
    }

    @Test
    void aWeeklyChartWithoutSignUpsShowsAnEmptyLineInsteadOfAnEmptyBox() throws Exception {
        jdbc.update("UPDATE users SET created_at = ?", java.sql.Timestamp.from(now.minus(Duration.ofDays(400))));

        String body = home("");

        assertThat(body).contains("Todavía no hay altas en estas 12 semanas.");
        assertThat(body).doesNotContain("class=\"admin-bars\"");
    }

    @Test
    void thePhoneHomeOffersTheThreeActionsTheOpenCountAndTwoNumbers() throws Exception {
        String body = home("");
        String phone = body.substring(body.indexOf("admin-home-phone"), body.indexOf("admin-home-wide"));

        assertThat(phone).contains("¿Qué necesitás hacer?", "Enviar enlace de invitación", "Renovar contraseña",
                "href=\"/admin/invitations\"", "href=\"/admin/users\"", "href=\"/admin/requests\"",
                "Ana, Ben", "Usuarios activos", "Altas 30 d", "Usuarios, actividad y métricas: en la web");
        assertThat(phone).containsPattern("<span class=\"pill admin-count\">3</span>");
    }

    @Test
    void theNavigationHasHomeFirstAndTheInvitationCountAndNoMetricsLink() throws Exception {
        String body = home("");

        assertThat(body).containsPattern("(?s)href=\"/admin\"\\s+aria-current=\"page\".*/admin/requests.*/admin/invitations.*"
                + "/admin/users.*/admin/activity");
        assertThat(body).containsPattern("<span class=\"admin-count-plain\"[^>]*>1</span>");
        assertThat(body).doesNotContain("Métricas").contains("Gestión");
        assertThat(body).containsPattern("<h1[^>]*>\\s*<svg[^>]*>.*?</svg>\\s*<span>Administración</span>\\s*</h1>");
    }

    @Test
    void onlyAnAdministratorReachesTheHome() throws Exception {
        mockMvc.perform(get("/admin")).andExpect(status().isNotFound());
        mockMvc.perform(get("/admin").with(user(TestUsers.principal(u2)))).andExpect(status().isNotFound());
        mockMvc.perform(get("/admin").param("range", "7").with(user(TestUsers.principal(u5))))
                .andExpect(status().isNotFound());
    }
}
