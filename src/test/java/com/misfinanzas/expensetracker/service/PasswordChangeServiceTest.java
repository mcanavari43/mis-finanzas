package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

/**
 * The self-service password change against the real schema, with no surrounding test
 * transaction so the commit the service performs (and the "after commit" ordering of the
 * session revocation) is the real one.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:PasswordChangeServiceTest;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class PasswordChangeServiceTest {

    private static final String CURRENT = "current-horse-battery";
    private static final String NEXT = "another-horse-battery";
    private static final String EMAIL = "ana@example.com";

    @Autowired
    private PasswordChangeService service;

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

    @MockitoSpyBean
    private SessionRevoker revoker;

    private long admin;
    private long ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        reset(revoker);
        admin = Owners.create(users, "admin@example.com");
        ana = users.saveAndFlush(new User(EMAIL, encoder.encode(CURRENT), UserRole.USER, Instant.now())).getId();
        limiter.clear("password:" + ana);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private String storedHash(long id) {
        return jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, id);
    }

    private String pendingReset(long target) {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(raw), target, admin, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        return raw;
    }

    private boolean resetRedeemable(String raw) {
        return tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.PASSWORD_RESET, Instant.now());
    }

    private PasswordRejectedException rejection(Runnable action) {
        try {
            action.run();
        } catch (PasswordRejectedException e) {
            return e;
        }
        throw new AssertionError("Expected the password change to be rejected");
    }

    @Test
    void aValidChangeStoresTheNewHashAndTheOldPasswordStopsWorking() {
        service.change(ana, CURRENT, NEXT, "session-1");

        String hash = storedHash(ana);
        assertThat(encoder.matches(NEXT, hash)).isTrue();
        assertThat(encoder.matches(CURRENT, hash)).isFalse();
        assertThat(hash).doesNotContain(NEXT);
    }

    @Test
    void aSelfChangeClearsTheAdminResetMarker() {
        jdbc.update("UPDATE users SET password_reset_by_admin_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now()), ana);
        assertThat(users.findPasswordResetByAdminAtById(ana)).isPresent();

        service.change(ana, CURRENT, NEXT, "session-1");

        assertThat(users.findPasswordResetByAdminAtById(ana)).isEmpty();
    }

    @Test
    void aWrongCurrentPasswordIsRejectedAndNothingChanges() {
        String before = storedHash(ana);

        PasswordRejectedException e = rejection(() -> service.change(ana, "not-the-current-one", NEXT, "session-1"));

        assertThat(e.getField()).isEqualTo("currentPassword");
        assertThat(e.getMessageKey()).isEqualTo("settings.password.current.invalid");
        assertThat(storedHash(ana)).isEqualTo(before);
        verify(revoker, never()).revokeAll(anyLong(), anyString(), any());
    }

    @Test
    void aMissingCurrentPasswordIsRejected() {
        String before = storedHash(ana);

        assertThat(rejection(() -> service.change(ana, null, NEXT, "session-1")).getField())
                .isEqualTo("currentPassword");
        assertThat(rejection(() -> service.change(ana, "", NEXT, "session-1")).getField())
                .isEqualTo("currentPassword");
        assertThat(storedHash(ana)).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({
            "short-pass1,register.password.tooShort",
            "ana@example.com,register.password.equalsEmail",
            "qwerty123456,register.password.common"})
    void thePolicyOfTheRegistrationApplies(String candidate, String key) {
        String before = storedHash(ana);

        PasswordRejectedException e = rejection(() -> service.change(ana, CURRENT, candidate, "session-1"));

        assertThat(e.getField()).isEqualTo("newPassword");
        assertThat(e.getMessageKey()).isEqualTo(key);
        assertThat(storedHash(ana)).isEqualTo(before);
        verify(revoker, never()).revokeAll(anyLong(), anyString(), any());
    }

    @Test
    void aTooLongPasswordIsRejected() {
        PasswordRejectedException e = rejection(() -> service.change(ana, CURRENT, "a".repeat(65), "session-1"));

        assertThat(e.getMessageKey()).isEqualTo("register.password.tooLong");
    }

    @Test
    void aSuccessfulChangeRevokesThePendingResetLinksOfThatUserOnly() {
        long ben = Owners.create(users, "ben@example.com");
        String mine = pendingReset(ana);
        String mineToo = pendingReset(ana);
        String bens = pendingReset(ben);

        service.change(ana, CURRENT, NEXT, "session-1");

        assertThat(resetRedeemable(mine)).isFalse();
        assertThat(resetRedeemable(mineToo)).isFalse();
        assertThat(tokens.findByTokenHash(TokenCodec.hash(mine)).orElseThrow().getRevokedAt()).isNotNull();
        assertThat(resetRedeemable(bens)).isTrue();
    }

    @Test
    void aRejectedChangeLeavesThePendingResetLinksAlone() {
        String link = pendingReset(ana);

        rejection(() -> service.change(ana, "wrong-current-pass", NEXT, "session-1"));
        rejection(() -> service.change(ana, CURRENT, "short", "session-1"));

        assertThat(resetRedeemable(link)).isTrue();
    }

    @Test
    void otherSessionsAndRememberMeAreRevokedAfterTheCommitKeepingTheCurrentSession() {
        AtomicReference<String> hashSeenByTheRevoker = new AtomicReference<>();
        doAnswer(invocation -> {
            hashSeenByTheRevoker.set(storedHash(ana));
            return invocation.callRealMethod();
        }).when(revoker).revokeAll(anyLong(), anyString(), any());
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used) VALUES (?, ?, ?, NOW())",
                "series-1", EMAIL, "token-1");
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used) VALUES (?, ?, ?, NOW())",
                "series-2", "admin@example.com", "token-2");

        service.change(ana, CURRENT, NEXT, "current-session");

        verify(revoker).revokeAll(eq(ana), eq(EMAIL), eq("current-session"));
        // The revocation ran after the new hash was committed, not inside the transaction.
        assertThat(encoder.matches(NEXT, hashSeenByTheRevoker.get())).isTrue();
        assertThat(jdbc.queryForList("SELECT username FROM persistent_logins", String.class))
                .containsExactly("admin@example.com");
    }

    @Test
    void withoutACurrentSessionEverythingIsRevoked() {
        service.change(ana, CURRENT, NEXT, null);

        verify(revoker).revokeAll(eq(ana), eq(EMAIL), isNull());
    }

    @Test
    void theSixthAttemptInTheWindowIsThrottledEvenWithTheRightPassword() {
        for (int attempt = 1; attempt <= 5; attempt++) {
            PasswordRejectedException e = rejection(() -> service.change(ana, "wrong-current-pass", NEXT, "s"));
            assertThat(e.getField()).isEqualTo("currentPassword");
        }
        String before = storedHash(ana);

        PasswordRejectedException e = rejection(() -> service.change(ana, CURRENT, NEXT, "s"));

        assertThat(e.getField()).isEqualTo("throttle");
        assertThat(e.getMessageKey()).isEqualTo("settings.password.throttled");
        assertThat(storedHash(ana)).isEqualTo(before);
        verify(revoker, never()).revokeAll(anyLong(), anyString(), any());
    }

    @Test
    void theThrottleIsPerUser() {
        long ben = users.saveAndFlush(new User("ben@example.com", encoder.encode(CURRENT), UserRole.USER,
                Instant.now())).getId();
        limiter.clear("password:" + ben);
        for (int attempt = 1; attempt <= 5; attempt++) {
            rejection(() -> service.change(ana, "wrong-current-pass", NEXT, "s"));
        }

        service.change(ben, CURRENT, NEXT, "s");

        assertThat(encoder.matches(NEXT, storedHash(ben))).isTrue();
    }

    @Test
    void anUnknownUserIsNotFound() {
        assertThatThrownBy(() -> service.change(987_654L, CURRENT, NEXT, "s"))
                .isInstanceOf(java.util.NoSuchElementException.class);
    }

    @Test
    void rejectionsNeverCarryThePasswords() {
        PasswordRejectedException wrong = rejection(() -> service.change(ana, "wrong-current-pass", NEXT, "s"));
        PasswordRejectedException weak = rejection(() -> service.change(ana, CURRENT, "short-pass1", "s"));

        assertThat(wrong.getMessage()).doesNotContain("wrong-current-pass").doesNotContain(NEXT);
        assertThat(weak.getMessage()).doesNotContain("short-pass1").doesNotContain(CURRENT);
    }
}
