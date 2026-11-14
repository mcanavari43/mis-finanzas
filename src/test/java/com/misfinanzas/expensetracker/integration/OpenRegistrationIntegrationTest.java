package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.security.ClientAddress;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import com.misfinanzas.expensetracker.web.RegistrationController;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.support.Owners;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public sign-up with {@code app.registration.open=true}, through the real security chain and database: the form
 * without an invitation, the landing copy, and the abuse caps (attempts per address, accounts per address per day,
 * accounts in total per day). Invitations keep working while it is on.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:OpenRegistrationIntegrationTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.registration.open=true",
        "app.registration.max-per-ip-per-day=2",
        "app.registration.max-per-day=4"})
@AutoConfigureMockMvc
@Import(OpenRegistrationIntegrationTest.RecordingMail.class)
class OpenRegistrationIntegrationTest {

    private static final List<OutboundEmail> SENT = new CopyOnWriteArrayList<>();
    private static final Pattern VERIFY_LINK = Pattern.compile("/verify-email\\?token=([\\w-]+)");

    /** Mail "configured", so email verification (#183) really issues and sends a link; sent mail is recorded. */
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

    private static final String PASSWORD = "correct-horse-battery";
    private static final String[] ADDRESSES = {"203.0.113.1", "203.0.113.2", "203.0.113.3", "127.0.0.1"};

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private RateLimiter limiter;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @BeforeEach
    void setUp() {
        cleanUp();
        for (String address : ADDRESSES) {
            limiter.clear("register:" + address);
            limiter.clear("signup:" + address);
            limiter.clear("signup-accounts:" + address);
        }
    }

    @AfterEach
    void cleanUp() {
        SENT.clear();
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    /** The form was shown some seconds ago in this session, as for a person filling it in. */
    private static RequestPostProcessor rendered() {
        return renderedSecondsAgo(10);
    }

    private static RequestPostProcessor renderedSecondsAgo(long seconds) {
        return request -> {
            MockHttpSession session = new MockHttpSession();
            session.setAttribute(RegistrationController.RENDERED_AT, Instant.now().minusSeconds(seconds));
            request.setSession(session);
            return request;
        };
    }

    private ResultActions signUp(String email, String address) throws Exception {
        return mockMvc.perform(post("/register").with(csrf()).with(from(address)).with(rendered()).param("email", email)
                .param("password", PASSWORD).param("confirmPassword", PASSWORD));
    }

    @Test
    void theLandingPageInvitesVisitorsToCreateAnAccountAndDropsTheInviteOnlyNotice() throws Exception {
        String html = mockMvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(html)
                .containsPattern("<a class=\"button button-primary\" href=\"/register\">Crear cuenta gratis</a>")
                .contains("Beta gratuita. Puede cambiar o cerrarse.")
                .doesNotContain("por invitación")
                .doesNotContain("href=\"/contacto\">Quiero usarla");
    }

    @Test
    void theFormIsShownWithoutAnInvitationAndCarriesNoTokenField() throws Exception {
        mockMvc.perform(get("/register"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"email\"")))
                .andExpect(content().string(containsString("name=\"password\"")))
                .andExpect(content().string(not(containsString("name=\"token\""))));
    }

    @Test
    void aVisitorSignsUpWithoutAnInvitationGetsDefaultCategoriesAndCanSignIn() throws Exception {
        signUp("Ana@Example.com", ADDRESSES[0])
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));

        long ana = users.findByEmail("ana@example.com").orElseThrow().getId();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class, ana))
                .isPositive();
        mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com").param("password", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void aPostWithoutACsrfTokenIsForbiddenAndCreatesNothing() throws Exception {
        mockMvc.perform(post("/register").with(from(ADDRESSES[0])).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isForbidden());

        assertThat(users.findByEmail("ana@example.com")).isEmpty();
    }

    @Test
    void theFormRejectsAWeakPasswordAndADuplicateEmailWithoutCreatingAnAccount() throws Exception {
        Owners.create(users, "taken@example.com");

        mockMvc.perform(post("/register").with(csrf()).with(rendered()).with(from(ADDRESSES[0])).param("email", "weak@example.com")
                        .param("password", "short").param("confirmPassword", "short"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("necesita al menos 12")));
        signUp("taken@example.com", ADDRESSES[0])
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ya está registrado")));

        assertThat(users.findByEmail("weak@example.com")).isEmpty();
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void oneAddressMayCreateOnlyItsDailyNumberOfAccounts() throws Exception {
        signUp("one@example.com", ADDRESSES[0]).andExpect(redirectedUrl("/dashboard"));
        signUp("two@example.com", ADDRESSES[0]).andExpect(redirectedUrl("/dashboard"));

        signUp("three@example.com", ADDRESSES[0])
                .andExpect(status().isTooManyRequests())
                .andExpect(content().string(not(containsString("name=\"password\""))));
        assertThat(users.findByEmail("three@example.com")).isEmpty();

        // Another address is not affected.
        signUp("three@example.com", ADDRESSES[1]).andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void signUpAttemptsArePausedPerAddressAfterTenEvenWhenTheyFail() throws Exception {
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/register").with(csrf()).with(rendered()).with(from(ADDRESSES[2])).param("email", "x@example.com")
                            .param("password", PASSWORD).param("confirmPassword", "different-password"))
                    .andExpect(status().isOk());
        }

        signUp("late@example.com", ADDRESSES[2]).andExpect(status().isTooManyRequests());
        assertThat(users.findByEmail("late@example.com")).isEmpty();
    }

    @Test
    void theSiteStopsAcceptingSignUpsOnceTheDailyCapIsReachedButInvitationsStillWork() throws Exception {
        // Four accounts in the last 24 hours (the cap); one older account does not count.
        for (int i = 0; i < 4; i++) {
            users.saveAndFlush(new User("recent" + i + "@example.com", "$2a$10$hash", UserRole.USER,
                    Instant.now().minusSeconds(3600)));
        }
        users.saveAndFlush(new User("old@example.com", "$2a$10$hash", UserRole.USER,
                Instant.now().minus(Duration.ofDays(2))));

        signUp("over@example.com", ADDRESSES[0])
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(containsString("Probá de nuevo mañana")));
        assertThat(users.findByEmail("over@example.com")).isEmpty();

        long admin = Owners.create(users, "admin@example.com");
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, null, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[1])).param("token", raw)
                        .param("email", "invited@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));
        assertThat(users.findByEmail("invited@example.com")).isPresent();
    }

    @Test
    void anInvalidInvitationIsStillRefusedWhileSignUpIsOpen() throws Exception {
        mockMvc.perform(get("/register").param("token", "no-such-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("name=\"password\""))));
    }

    @Test
    void aSignedInAdminCanOpenAndSubmitTheSignUpFormInsteadOfBeingSentToTheAdminHome() throws Exception {
        long id = users.saveAndFlush(new User("boss@example.com", "$2a$10$hash", UserRole.ADMIN,
                Instant.now().minus(Duration.ofDays(30)))).getId();
        AppUserPrincipal admin = new AppUserPrincipal(id, "boss@example.com", "{noop}unused", UserRole.ADMIN, true);

        mockMvc.perform(get("/register").with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"email\"")));
        mockMvc.perform(post("/register").with(user(admin)).with(csrf()).with(rendered()).with(from(ADDRESSES[1]))
                        .param("email", "friend@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));
        assertThat(users.findByEmail("friend@example.com")).isPresent();
    }

    @Test
    void aPublicSignUpStartsUnverifiedAndTheEmailedLinkVerifiesIt() throws Exception {
        signUp("ana@example.com", ADDRESSES[0]).andExpect(redirectedUrl("/dashboard"));

        User ana = users.findByEmail("ana@example.com").orElseThrow();
        assertThat(ana.isEmailVerified()).isFalse();
        await().atMost(Duration.ofSeconds(10)).until(() -> !SENT.isEmpty());
        assertThat(SENT).hasSize(1);
        assertThat(SENT.get(0).to()).isEqualTo("ana@example.com");
        Matcher link = VERIFY_LINK.matcher(SENT.get(0).text());
        assertThat(link.find()).isTrue();

        mockMvc.perform(get("/verify-email").param("token", link.group(1))).andExpect(status().isOk());
        assertThat(users.findById(ana.getId()).orElseThrow().isEmailVerified()).isTrue();
    }

    @Test
    void aRefusedSignUpSendsNoEmail() throws Exception {
        Owners.create(users, "taken@example.com");

        signUp("taken@example.com", ADDRESSES[0]).andExpect(status().isOk());

        Thread.sleep(500); // the mail executor would have run by now
        assertThat(SENT).isEmpty();
    }

    @Test
    void anInvitedAccountIsVerifiedAndGetsNoVerificationEmail() throws Exception {
        long admin = Owners.create(users, "admin@example.com");
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, null, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));

        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[1])).param("token", raw)
                        .param("email", "invited@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));

        assertThat(users.findByEmail("invited@example.com").orElseThrow().isEmailVerified()).isTrue();
        Thread.sleep(500);
        assertThat(SENT).isEmpty();
    }

    @Test
    void aFilledHoneypotGetsTheFormBackAndCreatesNothing() throws Exception {
        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[0])).with(rendered())
                        .param("email", "bot@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD).param("website", "https://spam.example"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("otra vez")))
                .andExpect(content().string(containsString("value=\"bot@example.com\"")));

        assertThat(users.findByEmail("bot@example.com")).isEmpty();
        assertThat(SENT).isEmpty();
    }

    @Test
    void aSubmissionFasterThanAPersonOrWithoutTheFormIsAskedToSendAgainAndThenWorks() throws Exception {
        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[0])).with(renderedSecondsAgo(0))
                        .param("email", "fast@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("otra vez")));
        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[0]))
                        .param("email", "fast@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("otra vez")));
        assertThat(users.findByEmail("fast@example.com")).isEmpty();

        signUp("fast@example.com", ADDRESSES[0]).andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void aFormThatComesBackWithAnErrorCanBeFixedAndSentInTheSameSession() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/register").session(session)).andExpect(status().isOk());
        session.setAttribute(RegistrationController.RENDERED_AT, Instant.now().minusSeconds(10));

        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[0])).session(session)
                        .param("email", "ana@example.com").param("password", "short").param("confirmPassword", "short"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("al menos 12")));
        mockMvc.perform(post("/register").with(csrf()).with(from(ADDRESSES[0])).session(session)
                        .param("email", "ana@example.com").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void addressesOfOneIpv6Slash64ShareTheDailyAccountCap() throws Exception {
        String first = "2001:db8:1:2::1";
        String second = "2001:db8:1:2:aaaa:bbbb:cccc:dddd";
        limiter.clear("signup:" + ClientAddress.of(first));
        limiter.clear("signup-accounts:" + ClientAddress.of(first));

        signUp("v6a@example.com", first).andExpect(redirectedUrl("/dashboard"));
        signUp("v6b@example.com", second).andExpect(redirectedUrl("/dashboard"));
        signUp("v6c@example.com", "2001:db8:1:2:ffff::9").andExpect(status().isTooManyRequests());

        assertThat(users.findByEmail("v6c@example.com")).isEmpty();
    }

    @Test
    void theFormExplainsThePasswordInAFriendlyWayAndCarriesTheHoneypot() throws Exception {
        mockMvc.perform(get("/register"))
                .andExpect(content().string(containsString("no hacen falta símbolos ni mayúsculas")))
                .andExpect(content().string(containsString("data-password-meter")))
                .andExpect(content().string(containsString("data-password-toggle")))
                .andExpect(content().string(containsString("name=\"website\"")));
    }
}
