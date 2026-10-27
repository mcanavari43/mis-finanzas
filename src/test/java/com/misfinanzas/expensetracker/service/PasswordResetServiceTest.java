package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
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
 * Redeeming an admin-issued reset link against the real schema, without a surrounding test
 * transaction, so the commit, the rollback and the concurrent redemptions are the real ones.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:PasswordResetServiceTest;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class PasswordResetServiceTest {

    private static final String OLD = "old-horse-battery-staple";
    private static final String NEW = "brand-new-horse-battery";
    private static final String EMAIL = "ana@example.com";

    @Autowired
    private PasswordResetService service;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private PasswordEncoder encoder;

    @MockitoSpyBean
    private SessionRevoker revoker;

    private long admin;
    private long ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        reset(revoker, encoder);
        admin = Owners.create(users, "admin@example.com");
        ana = users.saveAndFlush(new User(EMAIL, encoder.encode(OLD), UserRole.USER, Instant.now())).getId();
        reset(encoder);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private String link(long target, Instant expiresAt) {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(raw), target, admin, Instant.now().minusSeconds(60),
                expiresAt));
        return raw;
    }

    private String link(long target) {
        return link(target, Instant.now().plusSeconds(3600));
    }

    private boolean redeemable(String raw) {
        return tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.PASSWORD_RESET, Instant.now());
    }

    private String storedHash(long id) {
        return jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, id);
    }

    private PasswordRejectedException rejection(Runnable action) {
        try {
            action.run();
        } catch (PasswordRejectedException e) {
            return e;
        }
        throw new AssertionError("Expected the reset to be rejected");
    }

    @Test
    void aValidLinkSetsThePasswordAndSpendsTheLink() {
        String raw = link(ana);

        long changed = service.reset(raw, NEW);

        assertThat(changed).as("the account whose password changed").isEqualTo(ana);
        assertThat(encoder.matches(NEW, storedHash(ana))).isTrue();
        assertThat(encoder.matches(OLD, storedHash(ana))).isFalse();
        assertThat(redeemable(raw)).isFalse();
        assertThat(tokens.findByTokenHash(TokenCodec.hash(raw)).orElseThrow().getUsedAt()).isNotNull();
    }

    @Test
    void usingALinkAuditsResetUsedWithTheUserAsActor() {
        service.reset(link(ana), NEW);

        assertThat(jdbc.queryForList("SELECT action || '|' || actor_user_id FROM account_audit", String.class))
                .containsExactly("RESET_USED|" + ana);
        assertThat(jdbc.queryForList("SELECT detail FROM account_audit", String.class)).containsOnlyNulls();
    }

    @Test
    void aRejectedResetAuditsNothing() {
        String raw = link(ana);

        rejection(() -> service.reset(raw, "short"));
        rejection(() -> service.reset("not-a-link", NEW));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit", Integer.class)).isZero();
    }

    @Test
    void theAccountIsFlaggedAsResetThroughAnAdminLinkAndNobodyElseIs() {
        long ben = Owners.create(users, "ben@example.com");
        String raw = link(ana);

        service.reset(raw, NEW);

        assertThat(users.findPasswordResetByAdminAtById(ana)).hasValueSatisfying(at ->
                assertThat(at).isCloseTo(Instant.now(), within(10, java.time.temporal.ChronoUnit.SECONDS)));
        assertThat(users.findPasswordResetByAdminAtById(ben)).isEmpty();
        assertThat(users.findPasswordResetByAdminAtById(admin)).isEmpty();
    }

    @Test
    void aLinkTheUserRequestedForThemselvesDoesNotFlagTheAccountAsResetByAnAdmin() {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(raw), ana, ana, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));

        service.reset(raw, NEW);

        assertThat(encoder.matches(NEW, storedHash(ana))).isTrue();
        assertThat(users.findPasswordResetByAdminAtById(ana)).isEmpty();
    }

    @Test
    void theOtherPendingLinksOfTheAccountAreRevokedButNotSomeoneElses() {
        long ben = Owners.create(users, "ben@example.com");
        String used = link(ana);
        String sibling = link(ana);
        String bens = link(ben);

        service.reset(used, NEW);

        assertThat(redeemable(sibling)).isFalse();
        assertThat(tokens.findByTokenHash(TokenCodec.hash(sibling)).orElseThrow().getRevokedAt()).isNotNull();
        assertThat(redeemable(bens)).isTrue();
    }

    @Test
    void everySessionAndRememberMeTokenIsRevokedAfterTheCommitAndNobodyIsKept() {
        AtomicReference<String> hashSeenByTheRevoker = new AtomicReference<>();
        doAnswer(invocation -> {
            hashSeenByTheRevoker.set(storedHash(ana));
            return invocation.callRealMethod();
        }).when(revoker).revokeAll(anyLong(), anyString(), any());
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used) VALUES (?, ?, ?, NOW())",
                "series-1", EMAIL, "token-1");
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used) VALUES (?, ?, ?, NOW())",
                "series-2", "admin@example.com", "token-2");

        service.reset(link(ana), NEW);

        verify(revoker).revokeAll(eq(ana), eq(EMAIL), isNull());
        assertThat(encoder.matches(NEW, hashSeenByTheRevoker.get())).isTrue();
        assertThat(jdbc.queryForList("SELECT username FROM persistent_logins", String.class))
                .containsExactly("admin@example.com");
    }

    @Test
    void aLinkCannotBeUsedTwice() {
        String raw = link(ana);
        service.reset(raw, NEW);

        PasswordRejectedException e = rejection(() -> service.reset(raw, "yet-another-horse-battery"));

        assertThat(e.getField()).isEqualTo("token");
        assertThat(encoder.matches(NEW, storedHash(ana))).isTrue();
    }

    @Test
    void unusableLinksAreAllRejectedTheSameWayAndNothingChanges() {
        String before = storedHash(ana);
        String expired = link(ana, Instant.now().minusSeconds(1));
        String revoked = link(ana);
        tokens.revokePendingResets(ana, Instant.now());
        String invitation = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(invitation), admin, null, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));

        for (String raw : new String[]{expired, revoked, invitation, "no-such-token", "", null}) {
            PasswordRejectedException e = rejection(() -> service.reset(raw, NEW));
            assertThat(e.getField()).isEqualTo("token");
            assertThat(e.getMessageKey()).isEqualTo("reset.token.invalid");
        }

        assertThat(storedHash(ana)).isEqualTo(before);
        assertThat(users.findPasswordResetByAdminAtById(ana)).isEmpty();
        verify(revoker, never()).revokeAll(anyLong(), anyString(), any());
        // A request without a usable link never pays for BCrypt.
        verify(encoder, never()).encode(any());
    }

    @Test
    void theInvitationWasNotConsumedByTheFailedAttempt() {
        String invitation = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(invitation), admin, null, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));

        rejection(() -> service.reset(invitation, NEW));

        assertThat(tokens.isRedeemable(TokenCodec.hash(invitation), TokenPurpose.INVITATION, Instant.now())).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "short-pass1,register.password.tooShort",
            "ana@example.com,register.password.equalsEmail",
            "qwerty123456,register.password.common"})
    void aPasswordThatBreaksThePolicyIsRejectedAndTheLinkStaysUsable(String candidate, String key) {
        String raw = link(ana);
        String before = storedHash(ana);

        PasswordRejectedException e = rejection(() -> service.reset(raw, candidate));

        assertThat(e.getField()).isEqualTo("newPassword");
        assertThat(e.getMessageKey()).isEqualTo(key);
        assertThat(redeemable(raw)).isTrue();
        assertThat(storedHash(ana)).isEqualTo(before);
        assertThat(users.findPasswordResetByAdminAtById(ana)).isEmpty();
        verify(revoker, never()).revokeAll(anyLong(), anyString(), any());
    }

    @Test
    void aLinkOfADisabledAccountIsRejectedLikeAnyOtherBadLink() {
        String raw = link(ana);
        users.updateEnabled(ana, false);

        PasswordRejectedException e = rejection(() -> service.reset(raw, NEW));

        assertThat(e.getMessageKey()).isEqualTo("reset.token.invalid");
        assertThat(encoder.matches(OLD, storedHash(ana))).isTrue();
    }

    @Test
    void concurrentRedemptionsOfOneLinkSucceedExactlyOnce() throws Exception {
        String raw = link(ana);
        int racers = 6;
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < racers; i++) {
            String password = "racer-" + i + "-horse-battery";
            results.add(pool.submit(() -> {
                start.await();
                try {
                    service.reset(raw, password);
                    return true;
                } catch (PasswordRejectedException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int winners = 0;
        for (Future<Boolean> result : results) {
            if (result.get(30, TimeUnit.SECONDS)) {
                winners++;
            }
        }
        pool.shutdownNow();

        assertThat(winners).isEqualTo(1);
        assertThat(encoder.matches(OLD, storedHash(ana))).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token WHERE used_at IS NOT NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void rejectionsNeverCarryTheLinkOrThePassword() {
        String raw = link(ana);

        PasswordRejectedException weak = rejection(() -> service.reset(raw, "short-pass1"));
        PasswordRejectedException unknown = rejection(() -> service.reset("no-such-token-no-such-token", NEW));

        assertThat(weak.getMessage()).doesNotContain(raw).doesNotContain("short-pass1");
        assertThat(unknown.getMessage()).doesNotContain("no-such-token").doesNotContain(NEW);
    }
}
