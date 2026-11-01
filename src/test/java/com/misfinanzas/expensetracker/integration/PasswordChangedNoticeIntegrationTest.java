package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The "your password changed" email through the real security chain, database and mail executor: it follows a change
 * from Settings and the redemption of a reset link (self-service and admin-issued), and only those.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:PasswordChangedNoticeIntegrationTest;"
        + "MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class PasswordChangedNoticeIntegrationTest {

    private static final String OLD = "old-horse-battery-staple";
    private static final String NEW = "brand-new-horse-battery";
    private static final String ADDRESS = "198.51.100.77";
    private static final long WAIT_MILLIS = 5_000;
    private static final long QUIET_MILLIS = 500;

    @MockitoBean
    private EmailSender emails;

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

    private long admin;
    private long ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        when(emails.enabled()).thenReturn(true);
        limiter.clear("reset:" + ADDRESS);
        admin = Owners.create(users, "admin@example.com");
        ana = users.saveAndFlush(new User("ana@example.com", encoder.encode(OLD), UserRole.USER, Instant.now()))
                .getId();
        limiter.clear("password:" + ana);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/login").with(csrf()).param("email", "ana@example.com")
                        .param("password", OLD))
                .andExpect(redirectedUrl("/dashboard"))
                .andReturn().getRequest().getSession(false);
    }

    private String resetLinkCreatedBy(long creator) {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(raw), ana, creator, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        return raw;
    }

    private void redeem(String raw, String password) throws Exception {
        mockMvc.perform(post("/reset").with(csrf()).with(request -> {
                    request.setRemoteAddr(ADDRESS);
                    return request;
                }).param("token", raw).param("password", password).param("confirmPassword", password))
                .andExpect(redirectedUrl("/login?reset"));
    }

    private OutboundEmail theNotice() {
        ArgumentCaptor<OutboundEmail> sent = ArgumentCaptor.forClass(OutboundEmail.class);
        verify(emails, timeout(WAIT_MILLIS)).send(sent.capture());
        return sent.getValue();
    }

    private void assertItIsTheNoticeForAna(OutboundEmail email) {
        assertThat(email.to()).isEqualTo("ana@example.com");
        assertThat(email.subject()).isEqualTo("Se cambió tu contraseña de Mis Finanzas");
        assertThat(email.text()).contains("http://localhost:8080/forgot-password").doesNotContain("token")
                .doesNotContain(NEW).doesNotContain(OLD);
        assertThat(email.html()).doesNotContain("token").doesNotContain(NEW);
    }

    @Test
    void changingThePasswordInSettingsEmailsTheNotice() throws Exception {
        MockHttpSession session = login();

        mockMvc.perform(post("/settings/password").session(session).with(csrf()).param("currentPassword", OLD)
                        .param("newPassword", NEW).param("confirmPassword", NEW))
                .andExpect(redirectedUrl("/settings"));

        assertItIsTheNoticeForAna(theNotice());
    }

    @Test
    void redeemingASelfServiceResetLinkEmailsTheNotice() throws Exception {
        redeem(resetLinkCreatedBy(ana), NEW);

        assertItIsTheNoticeForAna(theNotice());
    }

    @Test
    void redeemingAnAdminIssuedResetLinkEmailsTheNotice() throws Exception {
        redeem(resetLinkCreatedBy(admin), NEW);

        assertItIsTheNoticeForAna(theNotice());
    }

    @Test
    void aRejectedChangeSendsNothing() throws Exception {
        MockHttpSession session = login();

        mockMvc.perform(post("/settings/password").session(session).with(csrf())
                        .param("currentPassword", "not-the-current-one").param("newPassword", NEW)
                        .param("confirmPassword", NEW))
                .andExpect(status().isOk());

        verify(emails, after(QUIET_MILLIS).never()).send(any());
    }

    @Test
    void withoutAMailServerTheChangeStillWorksAndNothingIsSent() throws Exception {
        when(emails.enabled()).thenReturn(false);
        MockHttpSession session = login();

        mockMvc.perform(post("/settings/password").session(session).with(csrf()).param("currentPassword", OLD)
                        .param("newPassword", NEW).param("confirmPassword", NEW))
                .andExpect(redirectedUrl("/settings"));

        verify(emails, never()).send(any());
        verify(emails, after(QUIET_MILLIS).never()).send(any());
    }
}
