package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SessionRevoker;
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
 * Registration through the real security chain and database: the page is public, CSRF is
 * enforced, the new account can sign in, a duplicate email keeps the invitation usable,
 * attempts are throttled per address, and neither the token nor the password reaches the
 * logs even with verbose logging on. Not transactional: the service commits and rolls back for real.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:RegistrationFlowIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "logging.level.com.misfinanzas=TRACE",
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=DEBUG",
        "logging.level.org.hibernate.SQL=DEBUG",
        "logging.level.org.hibernate.orm.jdbc.bind=TRACE"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RegistrationFlowIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery";
    private static final String ADDRESS = "198.51.100.77";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private RateLimiter limiter;

    @Autowired
    private JdbcTemplate jdbc;

    private long admin;

    @BeforeEach
    void setUp() {
        cleanUp();
        limiter.clear("register:" + ADDRESS);
        limiter.clear("register:127.0.0.1");
        admin = Owners.create(users, "admin@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM categories"); // new accounts get default categories
        jdbc.update("DELETE FROM users");
    }

    private String invitation() {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, null, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        return raw;
    }

    private boolean redeemable(String raw) {
        return tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.INVITATION, Instant.now());
    }

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    @Test
    void theRegistrationPageIsPublicAndNeverCached() throws Exception {
        String raw = invitation();

        mockMvc.perform(get("/register").param("token", raw))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"email\"")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Referrer-Policy", "same-origin"));
    }

    @Test
    void theFormLinksToThePrivacyNoticeWithoutAConsentCheckbox() throws Exception {
        String raw = invitation();

        mockMvc.perform(get("/register").param("token", raw))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Al crear la cuenta aceptás")))
                .andExpect(content().string(containsString("href=\"/privacidad\"")))
                .andExpect(content().string(not(containsString("type=\"checkbox\""))));
    }

    @Test
    void anInvalidLinkIsA404WithNoForm() throws Exception {
        mockMvc.perform(get("/register").param("token", "no-such-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("name=\"password\""))));
    }

    @Test
    void aPostWithoutACsrfTokenIsForbiddenAndCreatesNothing() throws Exception {
        String raw = invitation();

        mockMvc.perform(post("/register").param("token", raw).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isForbidden());

        assertThat(users.findByEmail("ana@example.com")).isEmpty();
        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void theNewAccountCanSignInAndTheInvitationIsSpent() throws Exception {
        String raw = invitation();

        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "Ana@Example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));

        assertThat(redeemable(raw)).isFalse();
        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));
        mockMvc.perform(get("/register").param("token", raw)).andExpect(status().isNotFound());
    }

    @Test
    void registeringThroughTheFormAuditsInvitationUsedWithTheNewAccountAsActor() throws Exception {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, "Ana", Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));

        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));

        long ana = users.findByEmail("ana@example.com").orElseThrow().getId();
        assertThat(jdbc.queryForMap("SELECT action, actor_user_id, target_user_id, detail FROM account_audit"))
                .containsEntry("action", "INVITATION_USED").containsEntry("actor_user_id", ana)
                .containsEntry("target_user_id", null)
                .containsEntry("detail", "invitation:" + tokens.findByTokenHash(TokenCodec.hash(raw)).orElseThrow().getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit WHERE detail LIKE '%Ana%'", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit WHERE detail LIKE ?", Integer.class,
                "%" + raw + "%")).isZero();
    }

    @Test
    void theLoginPageAnnouncesTheNewAccount() throws Exception {
        mockMvc.perform(get("/login").param("registered", ""))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Cuenta creada")));
        mockMvc.perform(get("/login"))
                .andExpect(content().string(not(containsString("Cuenta creada"))));
    }

    @Test
    void aDuplicateEmailShowsTheFormErrorAndTheSameLinkStillWorks() throws Exception {
        String raw = invitation();
        Owners.create(users, "ana@example.com");

        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ya está registrado")))
                .andExpect(content().string(containsString(raw)))
                .andExpect(content().string(not(containsString(PASSWORD))));
        assertThat(redeemable(raw)).isTrue();

        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ana.new@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void aWeakPasswordIsRejectedAndTheInvitationIsNotConsumed() throws Exception {
        String raw = invitation();

        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ana@example.com")
                        .param("password", "qwerty123456").param("confirmPassword", "qwerty123456"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("muy conocida y fácil de adivinar")));

        assertThat(users.findByEmail("ana@example.com")).isEmpty();
        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void aSpentLinkRegistersNobodyElse() throws Exception {
        String raw = invitation();
        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ana@example.com")
                .param("password", PASSWORD).param("confirmPassword", PASSWORD));

        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ben@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isNotFound());

        assertThat(users.findByEmail("ben@example.com")).isEmpty();
    }

    @Test
    void theTwentyFirstAttemptFromOneAddressIsThrottledAndOthersAreNot() throws Exception {
        for (int i = 0; i < RegistrationAttempts.LIMIT; i++) {
            mockMvc.perform(get("/register").param("token", "guess-" + i).with(from(ADDRESS)))
                    .andExpect(status().isNotFound());
        }

        mockMvc.perform(get("/register").param("token", "guess-next").with(from(ADDRESS)))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESS)).param("token", invitation())
                        .param("email", "ana@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(get("/register").param("token", "guess-next").with(from("198.51.100.78")))
                .andExpect(status().isNotFound());
        assertThat(users.findByEmail("ana@example.com")).isEmpty();
    }

    @Test
    void noRawTokenIsStoredAndNeitherTokenNorPasswordIsLogged(CapturedOutput output) throws Exception {
        String raw = invitation();

        mockMvc.perform(get("/register").param("token", raw)).andExpect(status().isOk());
        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ana@example.com")
                .param("password", PASSWORD).param("confirmPassword", PASSWORD));
        mockMvc.perform(post("/register").with(csrf()).param("token", raw).param("email", "ben@example.com")
                .param("password", "short-pw-1").param("confirmPassword", "short-pw-1"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token WHERE token_hash = ?", Integer.class, raw))
                .isZero();
        assertThat(output.getAll()).doesNotContain(raw).doesNotContain(PASSWORD).doesNotContain("short-pw-1");
    }

    /** Mirrors the controller's limit, so a change there fails this test on purpose. */
    private static final class RegistrationAttempts {
        static final int LIMIT = 20;
    }

    @Test
    void switchingLanguageFromTheInvitationLinkNeverCarriesTheTokenBack(CapturedOutput output) throws Exception {
        String raw = invitation();

        mockMvc.perform(post("/locale/it").with(csrf()).header("Referer", "http://localhost/register?token=" + raw))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/register"))
                .andExpect(header().string("Location", not(containsString(raw))));

        assertThat(output.getAll()).doesNotContain(raw);
    }

    @Test
    void visitingAValidLinkOverAndOverNeverGetsAnAddressThrottled() throws Exception {
        String raw = invitation();

        for (int i = 0; i < RegistrationAttempts.LIMIT + 5; i++) {
            mockMvc.perform(get("/register").param("token", raw).with(from(ADDRESS))).andExpect(status().isOk());
        }
    }

    @Test
    void failedPolicyAttemptsCountTowardTheThrottle() throws Exception {
        String raw = invitation();

        for (int i = 0; i < RegistrationAttempts.LIMIT; i++) {
            mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESS)).param("token", raw)
                            .param("email", "ana@example.com").param("password", "qwerty123456")
                            .param("confirmPassword", "qwerty123456"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get("/register").param("token", raw).with(from(ADDRESS)))
                .andExpect(status().isTooManyRequests());
    }

    @Autowired
    private SessionRevoker sessionRevoker;

    @Test
    void registeringSignsTheNewAccountInWithAFreshSessionAndRecordsTheLogin() throws Exception {
        String raw = invitation();
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/register").param("token", raw).session(session)).andExpect(status().isOk());
        String before = session.getId();

        mockMvc.perform(post("/register").with(csrf()).session(session).param("token", raw)
                        .param("email", "ana@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));

        assertThat(session.getId()).as("session fixation: a new id after signing in").isNotEqualTo(before);
        mockMvc.perform(get("/dashboard").session(session)).andExpect(status().isOk());
        assertThat(users.findByEmail("ana@example.com").orElseThrow().getLastLoginAt()).isNotNull();
    }

    @Test
    void theSessionOpenedByRegisteringIsRevokedLikeAnyOther() throws Exception {
        String raw = invitation();
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(post("/register").with(csrf()).session(session).param("token", raw)
                        .param("email", "ana@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));
        long ana = users.findByEmail("ana@example.com").orElseThrow().getId();

        sessionRevoker.revokeAll(ana, "ana@example.com", null);

        mockMvc.perform(get("/dashboard").session(session)).andExpect(redirectedUrl("/login"));
    }

    @Test
    void aRejectedRegistrationSignsNobodyIn() throws Exception {
        String raw = invitation();
        MockHttpSession session = new MockHttpSession();

        mockMvc.perform(post("/register").with(csrf()).session(session).param("token", raw)
                        .param("email", "ana@example.com").param("password", PASSWORD)
                        .param("confirmPassword", "something-else-entirely"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/dashboard").session(session)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("http://localhost/login"));
    }
}
