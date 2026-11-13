package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "Invitar" on a contact request, through the real security chain, invitation service and registration:
 * the invitation is an ordinary one linked to the request, its link is shown once with WhatsApp and email
 * links for the person, the row counts down, an expired or revoked one can be sent again, and the request
 * counts as handled once the person registers with it.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:AdminContactInvitationIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.public-base-url=https://finanzas.example.org"})
@AutoConfigureMockMvc
class AdminContactInvitationIT {

    private static final Pattern LINK =
            Pattern.compile("https://finanzas\\.example\\.org/register\\?token=([A-Za-z0-9_-]{43})");
    private static final String PASSWORD = "a-long-test-password-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    /** The real service; a test can make something happen while it is creating the invitation. */
    @MockitoSpyBean
    private AdminAccountService accounts;

    private long boss;
    private AppUserPrincipal admin;

    @BeforeEach
    void seed() {
        cleanUp();
        boss = users.saveAndFlush(new User("boss@example.com", "$2a$10$unused", UserRole.ADMIN,
                Instant.parse("2026-10-01T08:00:00Z"))).getId();
        admin = new AppUserPrincipal(boss, "boss@example.com", "{noop}unused", UserRole.ADMIN, true);
    }

    @AfterEach
    void cleanUp() {
        Mockito.reset(accounts);
        jdbc.update("DELETE FROM contact_request");
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM users");
    }

    private long request(String name, String contact, String locale) {
        jdbc.update("INSERT INTO contact_request (name, contact, current_methods, wish, locale, created_at)"
                + " VALUES (?, ?, 'NONE', 'Algo simple.', ?, NOW())", name, contact, locale);
        return jdbc.queryForObject("SELECT id FROM contact_request WHERE name = ?", Long.class, name);
    }

    private long request(String name, String contact, String locale, String channel) {
        long id = request(name, contact, locale);
        jdbc.update("UPDATE contact_request SET contact_channel = ? WHERE id = ?", channel, id);
        return id;
    }

    private Long invitationOf(long request) {
        return jdbc.queryForObject("SELECT invitation_id FROM contact_request WHERE id = ?", Long.class, request);
    }

    private String invite(long request) throws Exception {
        return mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf())
                        .param("id", String.valueOf(request)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** The list page (open requests only, nothing selected). */
    private String requestsPage() throws Exception {
        return mockMvc.perform(get("/admin/requests").with(user(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    /** The page with this request open in the detail panel. */
    private String detail(long request) throws Exception {
        return mockMvc.perform(get("/admin/requests").with(user(admin)).param("selected", String.valueOf(request)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** The same, listing every request (accepted ones too). */
    private String detailInAll(long request) throws Exception {
        return mockMvc.perform(get("/admin/requests").with(user(admin)).param("filter", "all")
                        .param("selected", String.valueOf(request)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String rawToken(String page) {
        Matcher matcher = LINK.matcher(page);
        assertThat(matcher.find()).as("an invitation link in the page").isTrue();
        return matcher.group(1);
    }

    @Test
    void invitingIssuesAnOrdinaryInvitationNamedAfterThePersonAndLinksIt() throws Exception {
        long ana = request("Ana", "+39 333 123 4567", "es");

        String page = invite(ana);

        Long invitation = invitationOf(ana);
        assertThat(invitation).isNotNull();
        assertThat(jdbc.queryForMap("SELECT purpose, label, created_by FROM account_token WHERE id = ?", invitation))
                .containsEntry("purpose", "INVITATION").containsEntry("label", "Ana").containsEntry("created_by", boss);
        // The same 48-hour lifetime as every invitation (app.tokens.invitation-ttl).
        assertThat(jdbc.queryForObject("SELECT DATEDIFF('MINUTE', created_at, expires_at) FROM account_token",
                Long.class)).isEqualTo(48 * 60);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit WHERE action = 'INVITATION_ISSUED'",
                Integer.class)).isEqualTo(1);

        String token = rawToken(page);
        assertThat(page).contains("Invitación creada.")
                .contains("Invitación enviada · vence en 47 h")
                .contains("href=\"https://wa.me/393331234567?text=%C2%A1Hola%21%20Te%20invito%20a%20Mis%20Finanzas")
                .contains("register%3Ftoken%3D" + token)
                .doesNotContain("mailto:")
                .containsPattern("<span[^>]*>para</span> <span>\\+393331234567</span>");
        // Shown once: the list afterwards has the countdown but no link.
        assertThat(detail(ana)).doesNotContain(token).contains("Invitación enviada · vence en 47 h")
                .doesNotContain("Reenviar invitación");
        // It is an ordinary pending invitation.
        assertThat(mockMvc.perform(get("/admin/invitations").with(user(admin))).andReturn().getResponse()
                .getContentAsString()).contains("Ana");
    }

    @Test
    void theInvitePageKeepsTheInvitedRequestOpenWithItsCountdownAndTheLinkInsideTheDetail() throws Exception {
        long ana = request("Ana", "+393331234567", "es", "WHATSAPP");
        request("Ben", "ben@example.com", "es");

        String page = invite(ana);

        assertThat(page).contains("has-selection", "class=\"card admin-detail\"", "Invitación enviada · vence en 47 h",
                "Invitación creada.");
        // The link sits inside the detail panel, after the request and before the actions; the invite button is gone.
        assertThat(page.indexOf("class=\"card admin-detail\"")).isLessThan(page.indexOf("id=\"issuedLink\""));
        assertThat(page).doesNotContain("button-primary admin-primary");
        // The other request is still in the list.
        assertThat(page).contains(">Ben<");
    }

    @Test
    void theInviteResponseIsNeverCachedBecauseItCarriesTheOneTimeLink() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");

        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test
    void theInviteResponseListsWhatTheAdminWasViewingAndABogusFilterIsTheDefault() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        long ben = request("Ben", "ben@example.com", "es");
        jdbc.update("UPDATE contact_request SET handled_at = NOW() WHERE id = ?", ben);

        String all = mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf())
                        .param("id", String.valueOf(ana)).param("filter", "all"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(all).contains(">Ben<").contains("filter=all&amp;selected=" + ben);

        long cora = request("Cora", "cora@example.com", "es");
        String bogus = mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf())
                        .param("id", String.valueOf(cora)).param("filter", "bogus"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(bogus).doesNotContain(">Ben<").doesNotContain("filter=all&amp;selected").doesNotContain("name=\"filter\"").contains(">Cora<");
    }

    @Test
    void theInviteRedirectsBackToTheSelectedRequestKeepingTheFilter() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        invite(ana);

        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf()).param("id", String.valueOf(ana))
                        .param("filter", "all"))
                .andExpect(redirectedUrl("/admin/requests?filter=all&selected=" + ana))
                .andExpect(flash().attribute("error", "admin.requests.invite.notNeeded"));
    }

    @Test
    void anEmailContactGetsAMailtoLinkAndTheGenericWhatsAppInThePersonsLanguage() throws Exception {
        long luca = request("Luca", "Luca <luca@example.it>", "it");

        String page = invite(luca);

        String token = rawToken(page);
        assertThat(page)
                .contains("href=\"mailto:luca@example.it?subject=Il%20tuo%20invito%20a%20Mis%20Finanzas&amp;body="
                        + "Ciao%21%20Ti%20invito%20su%20Mis%20Finanzas")
                .contains("register%3Ftoken%3D" + token)
                .contains("href=\"https://wa.me/?text=Ciao%21")
                .contains("Enviar por correo")
                .containsPattern("<span[^>]*>para</span> <span>luca@example.it</span>")
                .doesNotContainPattern("<span[^>]*>para</span> <span>\\+");
    }

    @Test
    void everyChosenMethodIsListedWithTheOtherAppName() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        jdbc.update("UPDATE contact_request SET current_methods = 'SPREADSHEET,BANK_APP,OTHER_APP',"
                + " other_app = 'Fintonic' WHERE id = ?", ana);

        assertThat(detail(ana).replaceAll("<[^>]+>", "").replaceAll("\\s+", " "))
                .contains("Excel o planilla &middot; La app de mi banco o Mercado Pago &middot; Otra app: Fintonic");
    }

    @Test
    void aWhatsAppRequestShowsItsChannelAndOnlyGetsTheWhatsAppLink() throws Exception {
        long ana = request("Ana", "+393331234567", "es", "WHATSAPP");

        assertThat(detail(ana)).contains("WhatsApp").contains("+393331234567")
                .contains("Invitar por WhatsApp").doesNotContain("Invitar por mail");
        String page = invite(ana);

        assertThat(page).contains("href=\"https://wa.me/393331234567?text=")
                .doesNotContain("mailto:").doesNotContain("Enviar por correo");
    }

    @Test
    void anEmailRequestShowsItsChannelAndOnlyGetsTheMailLink() throws Exception {
        long luca = request("Luca", "luca@example.it", "it", "EMAIL");

        assertThat(detail(luca)).contains("Email").contains("luca@example.it")
                .contains("Invitar por mail").doesNotContain("Invitar por WhatsApp");
        String page = invite(luca);

        assertThat(page).contains("href=\"mailto:luca@example.it?subject=").contains("Enviar por correo")
                .doesNotContain("https://wa.me").doesNotContain("Enviar por WhatsApp");
    }

    @Test
    void aRequestFromBeforeTheChannelExistedKeepsTheDetectionAndThePlainInviteLabel() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");

        assertThat(detail(ana)).contains("ana@example.com").contains("Invitar")
                .doesNotContain("Invitar por");
    }

    @Test
    void aRequestWithALiveInvitationIsNotInvitedTwice() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        invite(ana);
        Long first = invitationOf(ana);

        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(redirectedUrl("/admin/requests?selected=" + ana))
                .andExpect(flash().attribute("error", "admin.requests.invite.notNeeded"));

        assertThat(invitationOf(ana)).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(1);
    }

    @Test
    void aRequestDeletedWhileTheInvitationIsCreatedGetsNotFoundAndLeavesNoUsableLink() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        doAnswer(invocation -> {
            jdbc.update("DELETE FROM contact_request WHERE id = ?", ana); // deleted from another tab meanwhile
            return invocation.callRealMethod();
        }).when(accounts).issueInvitation(anyLong(), anyString());

        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/requests"))
                .andExpect(flash().attribute("error", "admin.requests.notFound"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token WHERE revoked_at IS NULL", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(1);
    }

    @Test
    void aDoubleSubmitKeepsTheFirstInvitationAndRevokesTheSecond() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        // The second click arrives while the first one is still creating its invitation: the first one wins.
        doAnswer(invocation -> {
            Object winner = invocation.callRealMethod();
            jdbc.update("UPDATE contact_request SET invitation_id = ? WHERE id = ?",
                    ((AdminAccountService.IssuedLink) winner).id(), ana);
            return invocation.callRealMethod();
        }).when(accounts).issueInvitation(anyLong(), anyString());

        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(redirectedUrl("/admin/requests?selected=" + ana))
                .andExpect(flash().attribute("error", "admin.requests.invite.notNeeded"));

        Long linked = invitationOf(ana);
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NULL FROM account_token WHERE id = ?", Boolean.class,
                linked)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token WHERE revoked_at IS NOT NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void anUnknownRequestCannotBeInvited() throws Exception {
        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).with(csrf()).param("id", "999999"))
                .andExpect(redirectedUrl("/admin/requests"))
                .andExpect(flash().attribute("error", "admin.requests.notFound"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
    }

    @Test
    void anExpiredInvitationCanBeSentAgainAndTheRequestPointsToTheNewOne() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        invite(ana);
        Long expired = invitationOf(ana);
        jdbc.update("UPDATE account_token SET expires_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), expired);

        assertThat(detail(ana)).contains("Invitación vencida").contains("Reenviar invitación");

        String page = invite(ana);

        assertThat(invitationOf(ana)).isNotNull().isNotEqualTo(expired);
        assertThat(rawToken(page)).isNotBlank();
        assertThat(detail(ana)).contains("Invitación enviada · vence en 47 h").doesNotContain("Invitación vencida");
    }

    @Test
    void aRevokedInvitationShowsAsRevokedAndCanBeSentAgain() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        invite(ana);
        Long revoked = invitationOf(ana);
        mockMvc.perform(post("/admin/invitations/revoke").with(user(admin)).with(csrf())
                .param("id", String.valueOf(revoked))).andExpect(redirectedUrl("/admin/invitations?selected=" + revoked));

        assertThat(detail(ana)).contains("Invitación revocada").contains("Reenviar invitación");

        invite(ana);
        assertThat(invitationOf(ana)).isNotEqualTo(revoked);
    }

    @Test
    void whenThePersonRegistersTheRequestCountsAsHandledAndLeavesTheList() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        long ben = request("Ben", "ben@example.com", "es");
        String token = rawToken(invite(ana));
        assertThat(requestsPage()).containsPattern("<span class=\"pill admin-count\">2</span>");

        // The person registers through the real sign-up flow.
        mockMvc.perform(post("/register").with(csrf()).param("token", token).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/login?registered"));

        String page = requestsPage();
        assertThat(page).contains("Ben").doesNotContain(">Ana<")
                .containsPattern("<span class=\"pill admin-count\">1</span>");
        assertThat(detailInAll(ana)).contains(">Ana<").contains("Aceptada")
                .contains("Invitación aceptada: ya tiene cuenta.");
        // Nothing was written to the request: the state is read from the used invitation.
        assertThat(jdbc.queryForObject("SELECT handled_at IS NULL FROM contact_request WHERE id = ?", Boolean.class,
                ana)).isTrue();
    }

    @Test
    void deletingARequestLeavesItsInvitationUsable() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        String token = rawToken(invite(ana));

        mockMvc.perform(post("/admin/requests/delete").with(user(admin)).with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(redirectedUrl("/admin/requests"));

        mockMvc.perform(post("/register").with(csrf()).param("token", token).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/login?registered"));
    }

    @Test
    void nobodyButTheAdminCanInvite() throws Exception {
        long ana = request("Ana", "ana@example.com", "es");
        long normal = users.saveAndFlush(new User("u@example.com", "$2a$10$unused", UserRole.USER,
                Instant.parse("2026-10-01T08:00:00Z"))).getId();

        mockMvc.perform(post("/admin/requests/invite").with(csrf()).param("id", String.valueOf(ana)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/admin/requests/invite").with(user(TestUsers.principal(normal))).with(csrf())
                .param("id", String.valueOf(ana))).andExpect(status().isNotFound());
        mockMvc.perform(post("/admin/requests/invite").with(user(admin)).param("id", String.valueOf(ana)))
                .andExpect(status().isForbidden());

        assertThat(invitationOf(ana)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
    }
}
