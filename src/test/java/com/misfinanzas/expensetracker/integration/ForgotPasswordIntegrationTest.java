package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "Forgot password" through the real security chain, database and executor: the page is public, CSRF is enforced, the
 * answer is the same for every address, and the email with a working link reaches only the owner of an account.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ForgotPasswordIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.forgot-password.min-fill-seconds=0"})
@AutoConfigureMockMvc
@Import(ForgotPasswordIntegrationTest.RecordingMail.class)
class ForgotPasswordIntegrationTest {

    private static final List<OutboundEmail> SENT = new CopyOnWriteArrayList<>();
    private static final Pattern TOKEN = Pattern.compile("/reset\\?token=([\\w-]+)");

    @TestConfiguration
    static class RecordingMail {
        @Bean
        @Primary
        EmailSender recordingEmailSender() {
            return new EmailSender() {
                @Override
                public boolean enabled() {
                    return true;
                }

                @Override
                public void send(OutboundEmail email) {
                    SENT.add(email);
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private AccountTokenService tokens;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        cleanUp();
        users.saveAndFlush(new User("ana@example.com", "$2a$10$hash", UserRole.USER, Instant.now()));
    }

    @AfterEach
    void cleanUp() {
        SENT.clear();
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private MockHttpSession openForm() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/forgot-password").session(session)).andExpect(status().isOk());
        return session;
    }

    private void submit(String email, String address) throws Exception {
        mockMvc.perform(post("/forgot-password").session(openForm()).with(csrf())
                        .with(request -> {
                            request.setRemoteAddr(address);
                            return request;
                        }).param("email", email).param("website", ""))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/forgot-password?sent"));
    }

    @Test
    void theFormIsPublicAndTheSignInPageLinksToIt() throws Exception {
        mockMvc.perform(get("/forgot-password")).andExpect(status().isOk());

        assertThat(mockMvc.perform(get("/login")).andReturn().getResponse().getContentAsString())
                .contains("href=\"/forgot-password\"").contains("¿Olvidaste tu contraseña?");
    }

    @Test
    void theSignInLinkIsInItalianForAnItalianBrowser() throws Exception {
        assertThat(mockMvc.perform(get("/login").header("Accept-Language", "it-IT,it;q=0.9")).andReturn().getResponse()
                .getContentAsString()).contains("href=\"/forgot-password\"").contains("Hai dimenticato la password?");
    }

    @Test
    void aPostWithoutACsrfTokenIsRefused() throws Exception {
        mockMvc.perform(post("/forgot-password").session(openForm()).param("email", "ana@example.com"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theOwnerOfAnAccountReceivesALinkThatResetsPasswordsOnlyForThem() throws Exception {
        submit("unknown@example.com", "198.51.100.1");
        submit("ana@example.com", "198.51.100.2");

        await().atMost(Duration.ofSeconds(10)).until(() -> !SENT.isEmpty());
        assertThat(SENT).as("only the account owner is mailed").hasSize(1);
        assertThat(SENT.get(0).to()).isEqualTo("ana@example.com");
        Matcher link = TOKEN.matcher(SENT.get(0).text());
        assertThat(link.find()).isTrue();
        assertThat(tokens.redeemableTarget(link.group(1), TokenPurpose.PASSWORD_RESET))
                .hasValue(users.findByEmail("ana@example.com").orElseThrow().getId());
        assertThat(jdbc.queryForList("SELECT action FROM account_audit ORDER BY id", String.class))
                .containsExactly("RESET_REQUESTED", "RESET_EMAIL_SENT");
    }
}
