package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.EmailDeliveryException;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/**
 * "Enviar por mail" on the invitation link card, through the real security chain and database: shown only to admins
 * and only when a mail server is configured; it emails the link that was issued (no second token), answers with
 * the result without SMTP details, and is CSRF-protected.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:AdminInvitationEmailIntegrationTest;"
        + "MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class AdminInvitationEmailIntegrationTest {

    private static final Pattern LINK = Pattern.compile("id=\"issuedLink\"[^>]*>([^<]+)</textarea>");
    private static final String SEND_BUTTON = "Enviar desde la app";

    @MockitoBean
    private EmailSender emails;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    private long adminId;

    @BeforeEach
    void setUp() {
        cleanUp();
        when(emails.enabled()).thenReturn(true);
        adminId = users.saveAndFlush(new User("boss@example.com", "$2a$10$hash", UserRole.ADMIN, Instant.now()))
                .getId();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM contact_request");
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        return request.with(user(TestUsers.admin(adminId))).with(csrf());
    }

    private String createInvitationPage() throws Exception {
        return mockMvc.perform(asAdmin(post("/admin/invitations").param("label", "for Ana"))).andReturn()
                .getResponse().getContentAsString();
    }

    private static String linkIn(String html) {
        Matcher matcher = LINK.matcher(html);
        assertThat(matcher.find()).as("the page shows the new link").isTrue();
        return matcher.group(1);
    }

    private static long invitationIdIn(String html) {
        Matcher matcher = Pattern.compile("/admin/invitations/(\\d+)/email").matcher(html);
        assertThat(matcher.find()).as("the card has the send-by-mail form").isTrue();
        return Long.parseLong(matcher.group(1));
    }

    private MockHttpServletRequestBuilder sendRequest(long id, String link, String to) {
        return asAdmin(post("/admin/invitations/" + id + "/email").param("link", link).param("to", to));
    }

    private int tokenCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class);
    }

    @Test
    void theCardOffersSendByMailToAnAdminWhenMailIsConfigured() throws Exception {
        String html = createInvitationPage();

        assertThat(html).contains(SEND_BUTTON).contains("name=\"to\"").contains("type=\"email\"")
                .contains("name=\"link\"");
    }

    @Test
    void theCardHidesItWhenNoMailServerIsConfigured() throws Exception {
        when(emails.enabled()).thenReturn(false);

        assertThat(createInvitationPage()).doesNotContain(SEND_BUTTON).doesNotContain("/email");
    }

    @Test
    void itEmailsTheSameLinkThatWasIssuedAndCreatesNoSecondToken() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);

        String answer = mockMvc.perform(sendRequest(invitationIdIn(page), link, "ana@example.com")).andReturn()
                .getResponse().getContentAsString();

        ArgumentCaptor<OutboundEmail> sent = ArgumentCaptor.forClass(OutboundEmail.class);
        verify(emails).send(sent.capture());
        assertThat(sent.getValue().to()).isEqualTo("ana@example.com");
        assertThat(sent.getValue().text()).contains(link);
        assertThat(sent.getValue().html()).contains("href=\"" + link + "\"");
        assertThat(tokenCount()).isEqualTo(1);
        assertThat(answer).contains("Invitación enviada por mail.").contains(link);
        assertThat(linkIn(answer)).isEqualTo(link);
        // The card comes back inside that invitation's detail panel, like right after creating it.
        assertThat(answer.indexOf("id=\"issuedLink\"")).as("the card sits in the invitation's panel")
                .isGreaterThan(answer.indexOf("<h2 id=\"invitationDetailHeading\"")).isPositive();
        assertThat(answer).contains("<h2 id=\"invitationDetailHeading\" class=\"admin-detail-title\">for Ana</h2>");
    }

    @Test
    void sendingFromAFilteredSearchKeepsTheFilterAndTheSearch() throws Exception {
        String page = mockMvc.perform(asAdmin(post("/admin/invitations").param("label", "for Ana")
                .param("filter", "all").param("q", "for"))).andReturn().getResponse().getContentAsString();
        String form = page.substring(page.indexOf("/email\""));
        assertThat(form.substring(0, form.indexOf("</form>"))).as("the mail form posts them back")
                .contains("name=\"filter\" value=\"all\"", "name=\"q\" value=\"for\"");
        long id = invitationIdIn(page);
        String link = linkIn(page);

        String answer = mockMvc.perform(sendRequest(id, link, "ana@example.com").param("filter", "all")
                .param("q", "for")).andReturn().getResponse().getContentAsString();

        assertThat(answer).contains("Invitación enviada por mail.")
                .containsPattern("href=\"/admin/invitations\\?filter=all&amp;q=for\"\\s+aria-current=\"true\"")
                .containsPattern("<input id=\"invitationSearch\"[^>]*value=\"for\"");
        // A link that is no longer pending goes back to the same list.
        mockMvc.perform(asAdmin(post("/admin/invitations/revoke").param("id", String.valueOf(id))));
        mockMvc.perform(sendRequest(id, link, "ana@example.com").param("filter", "all").param("q", "for"))
                .andExpect(redirectedUrl("/admin/invitations?filter=all&q=for"));
    }

    @Test
    void theSendIsRecordedInTheActivityLogByInvitationAndChannelOnly() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);

        mockMvc.perform(sendRequest(invitationIdIn(page), link, "ana@example.com"));

        List<String> shared = jdbc.queryForList(
                "SELECT detail FROM account_audit WHERE action = 'INVITATION_SHARED'", String.class);
        assertThat(shared).hasSize(1);
        assertThat(shared.get(0)).contains("EMAIL").doesNotContain("ana@example.com")
                .doesNotContain(link.substring(link.indexOf("token=") + 6));
    }

    @Test
    void aProviderFailureIsReportedWithoutDetailsAndKeepsTheLinkOnScreen() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);
        doThrow(new EmailDeliveryException()).when(emails).send(any());

        var result = mockMvc.perform(sendRequest(invitationIdIn(page), link, "ana@example.com")).andReturn();

        String answer = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).isEqualTo(502);
        assertThat(answer).contains("No se pudo enviar el mail.").doesNotContain("provider")
                .doesNotContain("EmailDeliveryException");
        assertThat(linkIn(answer)).isEqualTo(link);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit WHERE action = 'INVITATION_SHARED'",
                Integer.class)).isZero();
    }

    @Test
    void anUnknownLanguageFallsBackToSpanish() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);

        mockMvc.perform(sendRequest(invitationIdIn(page), link, "ana@example.com").param("lang", "fr"));

        ArgumentCaptor<OutboundEmail> sent = ArgumentCaptor.forClass(OutboundEmail.class);
        verify(emails).send(sent.capture());
        assertThat(sent.getValue().subject()).isEqualTo("Tu invitación a Mis Finanzas");
    }

    @Test
    void anAdminCanSendOnlyTenInvitationsAnHourAndTheCardComesBackWithAMessage() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);
        long id = invitationIdIn(page);
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(sendRequest(id, link, "ana@example.com"));
        }
        verify(emails, times(10)).send(any());

        var result = mockMvc.perform(sendRequest(id, link, "ana@example.com")).andReturn();

        String answer = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).isEqualTo(429);
        assertThat(answer).contains("Enviaste demasiados mails").contains(SEND_BUTTON);
        assertThat(linkIn(answer)).isEqualTo(link);
        verify(emails, times(10)).send(any());
    }

    @Test
    void anInvalidAddressSendsNothing() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);

        var result = mockMvc.perform(sendRequest(invitationIdIn(page), link, "not-an-address")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentAsString()).contains("Escribí una dirección de correo válida.");
        verify(emails, never()).send(any());
    }

    @Test
    void aLinkThatIsNotThePendingInvitationsOwnSendsNothing() throws Exception {
        String page = createInvitationPage();
        long id = invitationIdIn(page);

        for (String forged : new String[] {"https://evil.example.net/register?token=abc",
                "http://localhost:8080/register?token=not-a-real-token", "http://localhost:8080/reset?token=x", ""}) {
            var result = mockMvc.perform(sendRequest(id, forged, "ana@example.com")).andReturn();
            assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/admin/invitations");
        }

        verify(emails, never()).send(any());
    }

    @Test
    void aRevokedInvitationCannotBeEmailed() throws Exception {
        String page = createInvitationPage();
        long id = invitationIdIn(page);
        String link = linkIn(page);
        mockMvc.perform(asAdmin(post("/admin/invitations/revoke").param("id", String.valueOf(id))));

        mockMvc.perform(sendRequest(id, link, "ana@example.com"));

        verify(emails, never()).send(any());
    }

    @Test
    void withoutAMailServerThePostSendsNothingEither() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);
        when(emails.enabled()).thenReturn(false);

        var result = mockMvc.perform(sendRequest(invitationIdIn(page), link, "ana@example.com")).andReturn();

        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/admin/invitations");
        verify(emails, never()).send(any());
    }

    @Test
    void aSignedInNonAdminGetsNotFoundAndNothingIsSent() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);
        long id = invitationIdIn(page);

        var result = mockMvc.perform(post("/admin/invitations/" + id + "/email").with(user(TestUsers.principal(99)))
                .with(csrf()).param("link", link).param("to", "ana@example.com")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        verify(emails, never()).send(any());
    }

    @Test
    void anAnonymousVisitorIsSentToSignInAndNothingIsSent() throws Exception {
        var result = mockMvc.perform(post("/admin/invitations/1/email").with(csrf())
                .param("link", "http://localhost:8080/register?token=x").param("to", "ana@example.com")).andReturn();

        assertThat(result.getResponse().getStatus()).isIn(302, 404, 401, 403);
        verify(emails, never()).send(any());
    }

    @Test
    void withoutTheCsrfTokenTheSendIsRefused() throws Exception {
        String page = createInvitationPage();
        String link = linkIn(page);
        long id = invitationIdIn(page);

        var result = mockMvc.perform(post("/admin/invitations/" + id + "/email").with(user(TestUsers.admin(adminId)))
                .param("link", link).param("to", "ana@example.com")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        verify(emails, never()).send(any());
    }

    @Test
    void theListPageDoesNotOfferToSendByMailBecauseTheLinkIsNotKnownAnyMore() throws Exception {
        createInvitationPage();

        String list = mockMvc.perform(asAdmin(get("/admin/invitations"))).andReturn().getResponse()
                .getContentAsString();

        assertThat(list).doesNotContain(SEND_BUTTON);
    }

    @Test
    void invitingAContactRequestPrefillsTheAddressTheyLeftAndWritesInTheirLanguage() throws Exception {
        jdbc.update("INSERT INTO contact_request (name, contact, current_methods, wish, locale, created_at)"
                + " VALUES ('Giulia', 'giulia@example.com', 'NONE', 'Qualcosa di semplice.', 'it', NOW())");
        long request = jdbc.queryForObject("SELECT id FROM contact_request WHERE name = 'Giulia'", Long.class);

        String page = mockMvc.perform(asAdmin(post("/admin/requests/invite").param("id", String.valueOf(request))))
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains(SEND_BUTTON).contains("value=\"giulia@example.com\"");
        String link = linkIn(page);
        mockMvc.perform(sendRequest(invitationIdIn(page), link, "giulia@example.com").param("lang", "it"));
        ArgumentCaptor<OutboundEmail> sent = ArgumentCaptor.forClass(OutboundEmail.class);
        verify(emails).send(sent.capture());
        assertThat(sent.getValue().subject()).isEqualTo("Il tuo invito a Mis Finanzas");
        assertThat(sent.getValue().text()).contains(link);
    }
}
