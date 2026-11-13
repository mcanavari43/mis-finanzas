package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The default, {@code app.registration.open} unset: no account can be created without an invitation, whatever is
 * posted, and the landing page keeps the invite-only copy.
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:ClosedRegistrationIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class ClosedRegistrationIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private RateLimiter limiter;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @BeforeEach
    void setUp() {
        cleanUp();
        limiter.clear("register:127.0.0.1");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    @Test
    void theRegistrationPageWithoutAnInvitationIsA404WithNoForm() throws Exception {
        mockMvc.perform(get("/register"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("name=\"password\""))));
    }

    @Test
    void aSignUpPostWithoutAnInvitationCreatesNothing() throws Exception {
        mockMvc.perform(post("/register").with(csrf()).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isNotFound());

        assertThat(users.findByEmail("ana@example.com")).isEmpty();
    }

    @Test
    void theLandingPageKeepsTheInviteOnlyCopyAndTheRequestAccessAction() throws Exception {
        String html = mockMvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(html)
                .contains("Beta gratuita por invitación. Puede cambiar o cerrarse.")
                .containsPattern("<a class=\"button button-primary\" href=\"/contacto\">Quiero usarla</a>")
                .doesNotContain("href=\"/register\"");
    }
}
