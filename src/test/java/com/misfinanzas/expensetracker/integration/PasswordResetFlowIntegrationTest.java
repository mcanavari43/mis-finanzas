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
import org.springframework.test.web.servlet.request.RequestPostProcessor;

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
 * Redeeming a reset link through the real security chain and database: the page is public, CSRF is
 * enforced, nobody is signed in afterwards, the account's live sessions die, the new password works,
 * attempts are throttled per address, and neither the token nor a password reaches the logs even with
 * verbose logging on.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:PasswordResetFlowIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "logging.level.com.misfinanzas=TRACE",
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=DEBUG",
        "logging.level.org.hibernate.SQL=DEBUG",
        "logging.level.org.hibernate.orm.jdbc.bind=TRACE"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PasswordResetFlowIntegrationTest {

    private static final String OLD = "old-horse-battery-staple";
    private static final String NEW = "brand-new-horse-battery";
    private static final String ADDRESS = "198.51.100.88";
    private static final int LIMIT = 20;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder encoder;

    @Autowired
    private RateLimiter limiter;

    @Autowired
    private JdbcTemplate jdbc;

    private long admin;
    private long ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        limiter.clear("reset:" + ADDRESS);
        limiter.clear("reset:127.0.0.1");
        admin = Owners.create(users, "admin@example.com");
        ana = users.saveAndFlush(new User("ana@example.com", encoder.encode(OLD), UserRole.USER, Instant.now()))
                .getId();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM account_token");
        // Signing in gives an account without categories the default ones, so they go before their owners.
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    private String resetLink() {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(raw), ana, admin, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        return raw;
    }

    private boolean redeemable(String raw) {
        return tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.PASSWORD_RESET, Instant.now());
    }

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private MockHttpSession login(String email, String password) throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/login").with(csrf()).param("email", email)
                        .param("password", password))
                .andExpect(redirectedUrl("/dashboard"))
                .andReturn().getRequest().getSession(false);
    }

    @Test
    void theResetPageIsPublicAndNeverCached() throws Exception {
        mockMvc.perform(get("/reset").param("token", resetLink()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"password\"")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Referrer-Policy", "same-origin"));
    }

    @Test
    void anInvalidLinkIsA404WithNoForm() throws Exception {
        mockMvc.perform(get("/reset").param("token", "no-such-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("name=\"password\""))));
    }

    @Test
    void aPostWithoutACsrfTokenIsForbiddenAndChangesNothing() throws Exception {
        String raw = resetLink();
        String before = jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, ana);

        mockMvc.perform(post("/reset").param("token", raw).param("password", NEW).param("confirmPassword", NEW))
                .andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, ana))
                .isEqualTo(before);
        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void theNewPasswordWorksTheOldOneDoesNotAndNobodyIsSignedInByTheReset() throws Exception {
        String raw = resetLink();

        MockHttpSession afterReset = (MockHttpSession) mockMvc.perform(post("/reset").with(csrf())
                        .param("token", raw).param("password", NEW).param("confirmPassword", NEW))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?reset"))
                .andReturn().getRequest().getSession(false);

        if (afterReset != null) {
            mockMvc.perform(get("/dashboard").session(afterReset))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Location", containsString("/login")));
        }
        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", OLD))
                .andExpect(redirectedUrl("/login?error"));
        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", NEW))
                .andExpect(redirectedUrl("/dashboard"));
        mockMvc.perform(get("/reset").param("token", raw)).andExpect(status().isNotFound());
    }

    @Test
    void usingTheLinkAuditsResetUsedWithTheUserAsActor() throws Exception {
        mockMvc.perform(post("/reset").with(csrf()).param("token", resetLink()).param("password", NEW)
                        .param("confirmPassword", NEW))
                .andExpect(redirectedUrl("/login?reset"));

        assertThat(jdbc.queryForMap("SELECT action, actor_user_id, target_user_id, detail FROM account_audit"))
                .containsEntry("action", "RESET_USED").containsEntry("actor_user_id", ana)
                .containsEntry("target_user_id", null).containsEntry("detail", null);
    }

    @Test
    void theLoginPageAnnouncesTheResetOnlyWhenAsked() throws Exception {
        mockMvc.perform(get("/login").param("reset", ""))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Contraseña actualizada")));
        mockMvc.perform(get("/login"))
                .andExpect(content().string(not(containsString("Contraseña actualizada"))));
    }

    @Test
    void theLiveSessionOfTheAccountDiesButAnotherUsersSessionSurvives() throws Exception {
        users.saveAndFlush(new User("ben@example.com", encoder.encode(OLD), UserRole.USER, Instant.now()));
        MockHttpSession anas = login("ana@example.com", OLD);
        MockHttpSession bens = login("ben@example.com", OLD);
        mockMvc.perform(get("/dashboard").session(anas)).andExpect(status().isOk());

        mockMvc.perform(post("/reset").with(csrf()).param("token", resetLink()).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(redirectedUrl("/login?reset"));

        mockMvc.perform(get("/dashboard").session(anas))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/login")));
        mockMvc.perform(get("/dashboard").session(bens)).andExpect(status().isOk());
    }

    @Test
    void rememberMeTokensOfTheAccountAreDeleted() throws Exception {
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used) VALUES (?, ?, ?, NOW())",
                "series-1", "ana@example.com", "token-1");

        mockMvc.perform(post("/reset").with(csrf()).param("token", resetLink()).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(redirectedUrl("/login?reset"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins", Integer.class)).isZero();
    }

    @Test
    void aWeakPasswordIsRejectedAndTheLinkIsNotConsumed() throws Exception {
        String raw = resetLink();

        mockMvc.perform(post("/reset").with(csrf()).param("token", raw).param("password", "qwerty123456")
                        .param("confirmPassword", "qwerty123456"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("muy conocida y fácil de adivinar")));

        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void theTwentyFirstFailedAttemptFromOneAddressIsThrottledAndOthersAreNot() throws Exception {
        for (int i = 0; i < LIMIT; i++) {
            mockMvc.perform(get("/reset").param("token", "guess-" + i).with(from(ADDRESS)))
                    .andExpect(status().isNotFound());
        }

        mockMvc.perform(get("/reset").param("token", "guess-next").with(from(ADDRESS)))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(post("/reset").with(csrf()).with(from(ADDRESS)).param("token", resetLink())
                        .param("password", NEW).param("confirmPassword", NEW))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(get("/reset").param("token", "guess-next").with(from("198.51.100.89")))
                .andExpect(status().isNotFound());
    }

    @Test
    void visitingAValidLinkOverAndOverNeverGetsAnAddressThrottled() throws Exception {
        String raw = resetLink();

        for (int i = 0; i < LIMIT + 5; i++) {
            mockMvc.perform(get("/reset").param("token", raw).with(from(ADDRESS))).andExpect(status().isOk());
        }
    }

    @Test
    void switchingLanguageFromTheResetLinkNeverCarriesTheTokenBack(CapturedOutput output) throws Exception {
        String raw = resetLink();

        mockMvc.perform(post("/locale/it").with(csrf()).header("Referer", "http://localhost/reset?token=" + raw))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reset"))
                .andExpect(header().string("Location", not(containsString(raw))));

        assertThat(output.getAll()).doesNotContain(raw);
    }

    @Test
    void noRawTokenIsStoredAndNeitherTokenNorPasswordIsLogged(CapturedOutput output) throws Exception {
        String raw = resetLink();

        mockMvc.perform(get("/reset").param("token", raw)).andExpect(status().isOk());
        mockMvc.perform(post("/reset").with(csrf()).param("token", raw).param("password", "short-pw-1")
                .param("confirmPassword", "short-pw-1"));
        mockMvc.perform(post("/reset").with(csrf()).param("token", raw).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(redirectedUrl("/login?reset"));
        mockMvc.perform(post("/reset").with(csrf()).param("token", raw).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(status().isNotFound());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token WHERE token_hash = ?", Integer.class, raw))
                .isZero();
        assertThat(output.getAll()).doesNotContain(raw).doesNotContain(NEW).doesNotContain("short-pw-1")
                .doesNotContain(OLD);
    }

    private static final String NOTICE = "enlace emitido por el administrador";

    @Test
    void theResetUserSeesTheAdminNoticeOnTheDashboardAndSettingsAndNobodyElseDoes() throws Exception {
        users.saveAndFlush(new User("ben@example.com", encoder.encode(OLD), UserRole.USER, Instant.now()));
        mockMvc.perform(post("/reset").with(csrf()).param("token", resetLink()).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(redirectedUrl("/login?reset"));

        MockHttpSession anas = (MockHttpSession) mockMvc.perform(post("/login").with(csrf())
                        .param("email", "ana@example.com").param("password", NEW))
                .andExpect(redirectedUrl("/dashboard")).andReturn().getRequest().getSession(false);
        mockMvc.perform(get("/dashboard").session(anas)).andExpect(status().isOk())
                .andExpect(content().string(containsString(NOTICE)));
        mockMvc.perform(get("/settings").session(anas)).andExpect(status().isOk())
                .andExpect(content().string(containsString(NOTICE)));

        MockHttpSession bens = login("ben@example.com", OLD);
        mockMvc.perform(get("/dashboard").session(bens)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(NOTICE))));
        mockMvc.perform(get("/settings").session(bens)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(NOTICE))));
        mockMvc.perform(get("/dashboard").with(org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.user(
                                com.misfinanzas.expensetracker.support.TestUsers.principal(admin))))
                .andExpect(status().isOk()).andExpect(content().string(not(containsString(NOTICE))));
    }

    @Test
    void theNoticeFadesOnceTheResetIsOlderThanTheWindow() throws Exception {
        mockMvc.perform(post("/reset").with(csrf()).param("token", resetLink()).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(redirectedUrl("/login?reset"));
        MockHttpSession anas = (MockHttpSession) mockMvc.perform(post("/login").with(csrf())
                        .param("email", "ana@example.com").param("password", NEW))
                .andReturn().getRequest().getSession(false);

        jdbc.update("UPDATE users SET password_reset_by_admin_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now().minus(java.time.Duration.ofHours(3))), ana);

        mockMvc.perform(get("/dashboard").session(anas)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(NOTICE))));
    }

    @Test
    void changingYourOwnPasswordClearsTheNotice() throws Exception {
        mockMvc.perform(post("/reset").with(csrf()).param("token", resetLink()).param("password", NEW)
                .param("confirmPassword", NEW)).andExpect(redirectedUrl("/login?reset"));
        MockHttpSession anas = login("ana@example.com", NEW);
        mockMvc.perform(get("/dashboard").session(anas)).andExpect(status().isOk())
                .andExpect(content().string(containsString(NOTICE)));

        mockMvc.perform(post("/settings/password").session(anas).with(csrf()).param("currentPassword", NEW)
                .param("newPassword", OLD + "-2").param("confirmPassword", OLD + "-2"))
                .andExpect(redirectedUrl("/settings"));

        mockMvc.perform(get("/dashboard").session(anas)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(NOTICE))));
        mockMvc.perform(get("/settings").session(anas)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(NOTICE))));
    }
}
