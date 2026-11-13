package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.EmailVerificationService;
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
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Email verification (issue #183) through the real security chain, database and mail executor: the link that is
 * sent verifies the account, an expired or unknown link gets a clear error page, the banner follows the state, and
 * the resend button is limited.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:EmailVerificationIT;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Import(EmailVerificationIT.RecordingMail.class)
class EmailVerificationIT {

    private static final List<OutboundEmail> SENT = new CopyOnWriteArrayList<>();
    private static final Pattern TOKEN = Pattern.compile("/verify-email\\?token=([\\w-]+)");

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
    private EmailVerificationService verification;

    @Autowired
    private JdbcTemplate jdbc;

    private User ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        ana = users.saveAndFlush(User.unverified("ana@example.com", "$2a$10$hash", UserRole.USER, Instant.now()));
    }

    @AfterEach
    void cleanUp() {
        SENT.clear();
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private String startAndReceiveLink() {
        verification.startVerification(ana, Locale.forLanguageTag("es"));
        await().atMost(Duration.ofSeconds(10)).until(() -> !SENT.isEmpty());
        assertThat(SENT.get(0).to()).isEqualTo("ana@example.com");
        Matcher link = TOKEN.matcher(SENT.get(0).text());
        assertThat(link.find()).isTrue();
        return link.group(1);
    }

    private boolean verified() {
        return users.findById(ana.getId()).orElseThrow().isEmailVerified();
    }

    private String dashboard(User account) throws Exception {
        return mockMvc.perform(get("/dashboard").with(user(AppUserPrincipal.from(account))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void theEmailedLinkVerifiesTheAccountWithoutSigningIn() throws Exception {
        String token = startAndReceiveLink();

        String page = mockMvc.perform(get("/verify-email").param("token", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(page).contains("Tu dirección de email quedó confirmada");
        assertThat(verified()).isTrue();
        assertThat(mockMvc.perform(get("/verify-email").param("token", token)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("ya estaba confirmada");
    }

    @Test
    void anExpiredLinkGetsAClearErrorPage() throws Exception {
        String token = startAndReceiveLink();
        jdbc.update("UPDATE account_token SET expires_at = ?", java.sql.Timestamp.from(Instant.now().minusSeconds(1)));

        String page = mockMvc.perform(get("/verify-email").param("token", token).header("Accept-Language", "it"))
                .andExpect(status().isGone()).andReturn().getResponse().getContentAsString();

        assertThat(page).contains("Questo link è scaduto").contains("href=\"/login\"");
        assertThat(verified()).isFalse();
    }

    @Test
    void anUnknownLinkGetsAClearErrorPage() throws Exception {
        String page = mockMvc.perform(get("/verify-email").param("token", "not-a-real-token"))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();

        assertThat(page).contains("Este enlace no es válido");
    }

    @Test
    void theBannerShowsUntilTheAddressIsVerified() throws Exception {
        assertThat(dashboard(ana)).contains("Confirmá tu dirección de email").contains("action=\"/verify-email/resend\"");
        User bea = users.saveAndFlush(new User("bea@example.com", "$2a$10$hash", UserRole.USER, Instant.now()));
        assertThat(dashboard(bea)).doesNotContain("Confirmá tu dirección de email");

        mockMvc.perform(get("/verify-email").param("token", startAndReceiveLink())).andExpect(status().isOk());

        assertThat(dashboard(ana)).doesNotContain("Confirmá tu dirección de email");
    }

    @Test
    void resendIsLimitedAndReportsItsOutcome() throws Exception {
        verification.startVerification(ana, Locale.forLanguageTag("es"));

        mockMvc.perform(post("/verify-email/resend").with(user(AppUserPrincipal.from(ana))).with(csrf())
                        .param("from", "settings"))
                .andExpect(redirectedUrl("/settings"))
                .andExpect(flash().attribute("verifyResend", "RATE_LIMITED"));
        jdbc.update("UPDATE account_token SET created_at = ?",
                java.sql.Timestamp.from(Instant.now().minus(Duration.ofMinutes(2))));
        mockMvc.perform(post("/verify-email/resend").with(user(AppUserPrincipal.from(ana))).with(csrf()))
                .andExpect(redirectedUrl("/dashboard"))
                .andExpect(flash().attribute("verifyResend", "SENT"));
        await().atMost(Duration.ofSeconds(10)).until(() -> SENT.size() == 2);
    }

    @Test
    void resendNeedsASignedInAccountAndCsrf() throws Exception {
        mockMvc.perform(post("/verify-email/resend").with(csrf()))
                .andExpect(redirectedUrlPattern("**/login"));
        mockMvc.perform(post("/verify-email/resend").with(user(AppUserPrincipal.from(ana))))
                .andExpect(status().isForbidden());
    }
}
