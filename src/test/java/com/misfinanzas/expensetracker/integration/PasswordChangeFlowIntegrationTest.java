package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Changing one's own password through the real security chain and database: the current session
 * stays, every other session of the account and its remember-me tokens and pending reset links die,
 * another user is untouched, attempts are throttled, and no password reaches the logs.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:PasswordChangeFlowIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "logging.level.com.misfinanzas=TRACE",
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=DEBUG",
        "logging.level.org.hibernate.SQL=DEBUG",
        "logging.level.org.hibernate.orm.jdbc.bind=TRACE"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PasswordChangeFlowIntegrationTest {

    private static final String OLD = "old-horse-battery-staple";
    private static final String NEW = "brand-new-horse-battery";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private PasswordEncoder encoder;

    @Autowired
    private RateLimiter limiter;

    @Autowired
    private JdbcTemplate jdbc;

    private long ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        ana = users.saveAndFlush(new User("ana@example.com", encoder.encode(OLD), UserRole.USER, Instant.now()))
                .getId();
        limiter.clear("password:" + ana);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM account_token");
        // Signing in gives an account without categories the default ones, so they go before their owners.
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    private MockHttpSession login(String email) throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/login").with(csrf()).param("email", email)
                        .param("password", OLD))
                .andExpect(redirectedUrl("/dashboard"))
                .andReturn().getRequest().getSession(false);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder changeRequest(
            MockHttpSession session, String current, String next, String confirm) {
        return post("/settings/password").session(session).with(csrf()).param("currentPassword", current)
                .param("newPassword", next).param("confirmPassword", confirm);
    }

    @Test
    void theCurrentSessionStaysButEveryOtherSessionOfTheAccountDies() throws Exception {
        users.saveAndFlush(new User("ben@example.com", encoder.encode(OLD), UserRole.USER, Instant.now()));
        MockHttpSession current = login("ana@example.com");
        MockHttpSession other = login("ana@example.com");
        MockHttpSession bens = login("ben@example.com");

        mockMvc.perform(changeRequest(current, OLD, NEW, NEW))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"));

        mockMvc.perform(get("/dashboard").session(current)).andExpect(status().isOk());
        mockMvc.perform(get("/dashboard").session(other))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/login")));
        mockMvc.perform(get("/dashboard").session(bens)).andExpect(status().isOk());
    }

    @Test
    void theNewPasswordWorksAndTheOldOneNoLongerDoes() throws Exception {
        MockHttpSession current = login("ana@example.com");

        mockMvc.perform(changeRequest(current, OLD, NEW, NEW)).andExpect(redirectedUrl("/settings"));

        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", OLD))
                .andExpect(redirectedUrl("/login?error"));
        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", NEW))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void rememberMeTokensAndPendingResetLinksAreRevoked() throws Exception {
        MockHttpSession current = login("ana@example.com");
        long admin = Owners.create(users, "admin@example.com");
        String link = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(link), ana, admin, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used) VALUES (?, ?, ?, NOW())",
                "series-1", "ana@example.com", "token-1");

        mockMvc.perform(changeRequest(current, OLD, NEW, NEW)).andExpect(redirectedUrl("/settings"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins", Integer.class)).isZero();
        assertThat(tokens.isRedeemable(TokenCodec.hash(link), TokenPurpose.PASSWORD_RESET, Instant.now())).isFalse();
        mockMvc.perform(get("/reset").param("token", link)).andExpect(status().isNotFound());
    }

    @Test
    void aWrongCurrentPasswordChangesNothingAndKeepsEverySession() throws Exception {
        MockHttpSession current = login("ana@example.com");
        MockHttpSession other = login("ana@example.com");

        mockMvc.perform(changeRequest(current, "not-the-current-one", NEW, NEW))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("contraseña actual no es correcta")))
                .andExpect(content().string(not(containsString(NEW))));

        mockMvc.perform(get("/dashboard").session(other)).andExpect(status().isOk());
        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", OLD))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void theSixthAttemptIsThrottledEvenWithTheRightPassword() throws Exception {
        MockHttpSession current = login("ana@example.com");
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(changeRequest(current, "wrong-current-pass", NEW, NEW)).andExpect(status().isOk());
        }

        mockMvc.perform(changeRequest(current, OLD, NEW, NEW))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().string(containsString("Demasiados intentos")));

        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", OLD))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void anAnonymousVisitorIsSentToLoginAndNothingChanges() throws Exception {
        mockMvc.perform(post("/settings/password").with(csrf()).param("currentPassword", OLD)
                        .param("newPassword", NEW).param("confirmPassword", NEW))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/login")));

        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", OLD))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void noPasswordIsLoggedAtAnyLevel(CapturedOutput output) throws Exception {
        MockHttpSession current = login("ana@example.com");

        mockMvc.perform(changeRequest(current, "wrong-current-pass", "short-pw-1", "short-pw-1"));
        mockMvc.perform(changeRequest(current, OLD, NEW, NEW)).andExpect(redirectedUrl("/settings"));

        assertThat(output.getAll()).doesNotContain(NEW).doesNotContain("short-pw-1")
                .doesNotContain("wrong-current-pass").doesNotContain(OLD);
    }
}
