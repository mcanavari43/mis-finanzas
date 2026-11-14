package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The funnel events through the real security chain with analytics enabled: the meta appears on the page a real
 * success redirects to, exactly once, and a refresh or a direct visit gets none.
 */
@SpringBootTest(properties = {
        "app.public-base-url=https://finanzas.example.org",
        "app.analytics.host=https://analytics.example.org",
        "app.analytics.website-id=123e4567-e89b-12d3-a456-426614174000",
        "app.contact.min-fill-seconds=0"})
@AutoConfigureMockMvc
class AnalyticsEventsIT {

    private static final String META = "<meta name=\"analytics-event\" content=\"%s\"";
    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM contact_request");
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    private String dashboard(MockHttpSession session) throws Exception {
        return mockMvc.perform(get("/dashboard").session(session)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    private String page(String path, String param, MockHttpSession session) throws Exception {
        return mockMvc.perform(get(path).param(param, "").session(session)).andReturn().getResponse()
                .getContentAsString();
    }

    @Test
    void aStoredContactRequestReportsTheEventOnTheThankYouPageOnce() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/contacto").session(session));

        mockMvc.perform(post("/contacto").with(csrf()).session(session).param("name", "Ana")
                        .param("contactChannel", "EMAIL").param("contactEmail", "ana@example.com")
                        .param("currentMethods", "PAPER").param("wish", "A budget alert.").param("website", ""))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(page("/contacto", "sent", session)).contains(META.formatted("access-request-sent"));
        assertThat(page("/contacto", "sent", session)).doesNotContain("analytics-event");
    }

    @Test
    void aRegistrationReportsTheEventOnTheDashboardItLandsOnOnce() throws Exception {
        long admin = Owners.create(users, "admin@example.com");
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, null, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        MockHttpSession session = new MockHttpSession();

        assertThat(page("/login", "registered", new MockHttpSession())).doesNotContain("analytics-event");
        mockMvc.perform(post("/register").with(csrf()).session(session).param("token", raw)
                        .param("email", "ana@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));

        // Registering signed the account in, so the same session opens the dashboard.
        assertThat(dashboard(session)).contains(META.formatted("registration-completed"));
        assertThat(dashboard(session)).doesNotContain("analytics-event");
    }
}
