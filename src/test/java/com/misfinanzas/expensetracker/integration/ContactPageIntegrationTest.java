package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The "Quiero usarla" form through the real production security chain and database: public, CSRF-protected,
 * POST/redirect/GET, and stored in {@code contact_request}. The minimum fill time is off here
 * ({@code ContactControllerTest} covers it with a controlled clock).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ContactPageIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.contact.min-fill-seconds=0"})
@AutoConfigureMockMvc
class ContactPageIntegrationTest {

    private static final Pattern CSRF = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM contact_request");
    }

    private String csrfOf(String html) {
        Matcher matcher = CSRF.matcher(html);
        assertThat(matcher.find()).as("a _csrf field in the contact form").isTrue();
        return matcher.group(1);
    }

    @Test
    void anAnonymousVisitorCanOpenTheFormWhichIsCsrfProtectedAndHasNoInlineCode() throws Exception {
        String html = mockMvc.perform(get("/contacto")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("¡Gracias por el interés!").contains("action=\"/contacto\"")
                .contains("name=\"robots\" content=\"noindex, nofollow\"")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>")
                .doesNotContain(" style=\"")
                .doesNotContainPattern("\\son[a-z]+=\"")
                .doesNotContain("class=\"tabbar\"");
        assertThat(csrfOf(html)).isNotBlank();
    }

    @Test
    void aPostWithoutTheCsrfTokenIsRefusedAndStoresNothing() throws Exception {
        mockMvc.perform(post("/contacto").param("name", "Ana").param("contactChannel", "EMAIL")
                .param("contactEmail", "ana@example.com").param("currentMethods", "NONE")
                .param("wish", "y")).andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contact_request", Integer.class)).isZero();
    }

    @Test
    void aVisitorSendsTheFormAndIsThanked() throws Exception {
        MockHttpSession session = new MockHttpSession();
        String form = mockMvc.perform(get("/contacto").session(session)).andReturn().getResponse()
                .getContentAsString();

        mockMvc.perform(post("/contacto").session(session).param("_csrf", csrfOf(form))
                        .param("name", " Ana ").param("contactChannel", "WHATSAPP")
                        .param("contactWhatsapp", "+39 333 1234567")
                        .param("currentMethods", "OTHER_APP").param("otherApp", "Fintonic")
                        .param("otherAppsFeedback", "Pedía acceso al banco.")
                        .param("wish", "Escanear tickets.").param("website", ""))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/contacto?sent"));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM contact_request");
        assertThat(row).containsEntry("name", "Ana").containsEntry("contact", "+393331234567")
                .containsEntry("contact_channel", "WHATSAPP").containsEntry("current_methods", "OTHER_APP").containsEntry("other_app", "Fintonic")
                .containsEntry("other_apps_feedback", "Pedía acceso al banco.")
                .containsEntry("wish", "Escanear tickets.").containsEntry("locale", "es")
                .containsEntry("handled_at", null);
        assertThat(row.get("created_at")).isNotNull();
        // The arrival is audited with no actor (a visitor) and a reference to the request, not the name.
        assertThat(jdbc.queryForMap("SELECT action, actor_user_id, target_user_id, detail FROM account_audit"))
                .containsEntry("action", "REQUEST_RECEIVED").containsEntry("actor_user_id", null)
                .containsEntry("target_user_id", null)
                .containsEntry("detail", "request:" + jdbc.queryForObject("SELECT id FROM contact_request", Long.class));

        assertThat(mockMvc.perform(get("/contacto").param("sent", "").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString())
                .contains("¡Gracias! Te escribo pronto, de persona a persona.");
    }

    @Test
    void anItalianVisitorsRequestIsStoredAsItalian() throws Exception {
        MockHttpSession session = new MockHttpSession();
        Cookie lang = new Cookie("lang", "it");
        String form = mockMvc.perform(get("/contacto").session(session).cookie(lang)).andReturn().getResponse()
                .getContentAsString();
        assertThat(form).contains("Come ti chiami?");

        mockMvc.perform(post("/contacto").session(session).cookie(lang).param("_csrf", csrfOf(form))
                        .param("name", "Luca").param("contactChannel", "EMAIL").param("contactEmail", "luca@example.it")
                        .param("currentMethods", "BANK_APP")
                        .param("wish", "Budget mensili."))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(jdbc.queryForObject("SELECT locale FROM contact_request", String.class)).isEqualTo("it");
    }

    @Test
    void theThankYouPageOpensNoSessionAndHasNoForm() throws Exception {
        org.springframework.test.web.servlet.MvcResult result = mockMvc.perform(get("/contacto").param("sent", ""))
                .andExpect(status().isOk()).andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("¡Gracias! Te escribo pronto")
                .doesNotContain("<form").doesNotContain("_csrf");
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getCookie("JSESSIONID")).isNull();
    }

    @Test
    void aNulCharacterNeverReachesTheDatabaseNorBreaksTheRequest() throws Exception {
        MockHttpSession session = new MockHttpSession();
        String form = mockMvc.perform(get("/contacto").session(session)).andReturn().getResponse()
                .getContentAsString();

        mockMvc.perform(post("/contacto").session(session).param("_csrf", csrfOf(form))
                        .param("name", "A\u0000na").param("contactChannel", "EMAIL")
                        .param("contactEmail", "ana@example.com\u0000")
                        .param("currentMethods", "NONE").param("wish", "Algo\u0000 simple."))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(jdbc.queryForMap("SELECT name, contact, wish FROM contact_request"))
                .containsEntry("name", "Ana").containsEntry("contact", "ana@example.com")
                .containsEntry("wish", "Algo simple.");
    }

    @Test
    void contactSubmissionsAreNotCountedInTheSharedLoginLimiter(
            @Autowired com.misfinanzas.expensetracker.security.RateLimiter sharedLimiter) throws Exception {
        MockHttpSession session = new MockHttpSession();
        String form = mockMvc.perform(get("/contacto").session(session)).andReturn().getResponse()
                .getContentAsString();
        mockMvc.perform(post("/contacto").session(session).param("_csrf", csrfOf(form)).param("name", "Ana")
                .param("contactChannel", "EMAIL").param("contactEmail", "ana@example.com")
                .param("currentMethods", "NONE").param("wish", "y"))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(sharedLimiter.isBlocked("contact:127.0.0.1", 1, java.time.Duration.ofHours(1))).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contact_request", Integer.class)).isEqualTo(1);
    }

    @Test
    void aSignedInUserCanOpenItToo() throws Exception {
        mockMvc.perform(get("/contacto").with(user(TestUsers.principal(1)))).andExpect(status().isOk());
    }

    @Test
    void onlyTheExactPathIsPublic() throws Exception {
        mockMvc.perform(get("/contacto/extra")).andExpect(status().is3xxRedirection());
    }
}
