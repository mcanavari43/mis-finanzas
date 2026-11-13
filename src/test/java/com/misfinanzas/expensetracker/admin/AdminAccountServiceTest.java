package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.admin.AdminAccountService.InvitationView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.ResetView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.UserView;
import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.AccountAuditRecorder;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The admin use cases against the real schema, with no surrounding test transaction so the
 * commits, the row lock and the rollbacks are the real ones. The session revoker is a mock:
 * its own behaviour is covered by SessionRevokerTest and the end-to-end admin test.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:AdminAccountServiceTest;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class AdminAccountServiceTest {

    private static final String BASE_URL = "https://finanzas.example.org";

    @Autowired
    private UserRepository users;

    @Autowired
    private AccountTokenRepository tokenRepository;

    @Autowired
    private AccountTokenService tokens;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AccountAuditRepository audit;

    @Autowired
    private com.misfinanzas.expensetracker.service.ContactRequestService contactRequests;

    private SessionRevoker revoker;
    private AdminAccountService service;
    private Long actorId;

    private AdminAccountService serviceFor(String baseUrl) {
        return serviceFor(baseUrl, false);
    }

    private AdminAccountService serviceFor(String baseUrl, boolean requireHttps) {
        return new AdminAccountService(users, tokens, audit, new AccountAuditRecorder(audit, Clock.systemUTC()),
                contactRequests, revoker, transactionManager, baseUrl,
                requireHttps);
    }

    /** An account that performs the admin actions without counting as an enabled admin (it is a plain user). */
    private synchronized long actor() {
        if (actorId == null) {
            actorId = account("actor@example.com", UserRole.USER, true);
        }
        return actorId;
    }

    @BeforeEach
    void setUp() {
        cleanUp();
        revoker = Mockito.mock(SessionRevoker.class);
        actorId = null;
        service = serviceFor(BASE_URL);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private long account(String email, UserRole role, boolean enabled) {
        long id = users.saveAndFlush(new User(email, "$2a$10$hash", role, Instant.parse("2026-10-01T08:00:00Z")))
                .getId();
        if (!enabled) {
            jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", id);
        }
        return id;
    }

    private boolean enabled(long id) {
        return jdbc.queryForObject("SELECT enabled FROM users WHERE id = ?", Boolean.class, id);
    }

    private static String tokenOf(IssuedLink link, String path) {
        assertThat(link.url()).startsWith(BASE_URL + path + "?token=");
        return link.url().substring((BASE_URL + path + "?token=").length());
    }

    private AdminRejectedException rejection(Runnable action) {
        try {
            action.run();
        } catch (AdminRejectedException e) {
            return e;
        }
        throw new AssertionError("Expected the action to be rejected");
    }

    // ---- listing users --------------------------------------------------------------------

    @Test
    void usersAreListedWithOnlyAccountDetailsInCreationOrder() {
        long ana = account("ana@example.com", UserRole.USER, true);
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        users.recordLogin(ana, Instant.parse("2026-10-09T12:00:00Z"));

        List<UserView> listed = service.listUsers();

        assertThat(listed).extracting(UserView::id).containsExactly(ana, boss);
        UserView first = listed.get(0);
        assertThat(first.email()).isEqualTo("ana@example.com");
        assertThat(first.enabled()).isTrue();
        assertThat(first.createdAt()).isEqualTo(Instant.parse("2026-10-01T08:00:00Z"));
        assertThat(first.lastLoginAt()).isEqualTo(Instant.parse("2026-10-09T12:00:00Z"));
        assertThat(listed.get(1).lastLoginAt()).isNull();
        assertThat(listed.get(1).role()).isEqualTo(UserRole.ADMIN);
    }

    @Test
    void theUserViewCannotCarryAnythingBeyondTheAccountFields() {
        assertThat(Arrays.stream(UserView.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactlyInAnyOrder("id", "email", "role", "enabled", "createdAt", "lastLoginAt");
        assertThat(Arrays.stream(ResetView.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactlyInAnyOrder("id", "userId", "userEmail", "createdAt", "expiresAt");
        assertThat(Arrays.stream(InvitationView.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactlyInAnyOrder("id", "label", "createdAt", "expiresAt", "usedAt", "revokedAt");
    }

    // ---- enabling and disabling -----------------------------------------------------------

    @Test
    void disablingAUserPersistsItAndKillsItsSessionsAndRememberMeTokens() {
        account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);

        service.setEnabled(actor(), ana, false);

        assertThat(enabled(ana)).isFalse();
        verify(revoker).revokeAll(Mockito.eq(ana), Mockito.eq("ana@example.com"), isNull());
    }

    @Test
    void enablingAUserPersistsItWithoutRevokingAnything() {
        long ana = account("ana@example.com", UserRole.USER, false);

        service.setEnabled(actor(), ana, true);

        assertThat(enabled(ana)).isTrue();
        verify(revoker, never()).revokeAll(anyLong(), anyString(), Mockito.any());
    }

    @Test
    void theOnlyEnabledAdminCannotDisableThemselves() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        account("ana@example.com", UserRole.USER, true);

        AdminRejectedException rejected = rejection(() -> service.setEnabled(actor(), boss, false));

        assertThat(rejected.getMessageKey()).isEqualTo("admin.error.lastAdmin");
        assertThat(enabled(boss)).isTrue();
        verify(revoker, never()).revokeAll(anyLong(), anyString(), Mockito.any());
    }

    @Test
    void anAdminCanDisableAnotherAdminButNotTheLastOne() {
        long first = account("first@example.com", UserRole.ADMIN, true);
        long second = account("second@example.com", UserRole.ADMIN, true);

        service.setEnabled(actor(), second, false);

        assertThat(enabled(second)).isFalse();
        assertThat(rejection(() -> service.setEnabled(actor(), first, false)).getMessageKey())
                .isEqualTo("admin.error.lastAdmin");
        assertThat(enabled(first)).isTrue();
    }

    @Test
    void adminsThatAreAlreadyDisabledDoNotCountAsEnabled() {
        long active = account("active@example.com", UserRole.ADMIN, true);
        account("gone@example.com", UserRole.ADMIN, false);

        assertThat(rejection(() -> service.setEnabled(actor(), active, false)).getMessageKey())
                .isEqualTo("admin.error.lastAdmin");
        assertThat(enabled(active)).isTrue();
    }

    @Test
    void aDisabledAdminCanBeEnabledAgainAndThenOneOfTwoCanBeDisabled() {
        long first = account("first@example.com", UserRole.ADMIN, true);
        long second = account("second@example.com", UserRole.ADMIN, false);

        service.setEnabled(actor(), second, true);
        service.setEnabled(actor(), first, false);

        assertThat(enabled(first)).isFalse();
        assertThat(enabled(second)).isTrue();
    }

    @Test
    void disablingAnUnknownUserIsNotFound() {
        assertThatThrownBy(() -> service.setEnabled(actor(), 987654L, false)).isInstanceOf(NoSuchElementException.class);
        verify(revoker, never()).revokeAll(anyLong(), anyString(), Mockito.any());
    }

    @Test
    void twoAdminsDisablingEachOtherAtTheSameTimeNeverLeaveNoneEnabled() throws Exception {
        long first = account("first@example.com", UserRole.ADMIN, true);
        long second = account("second@example.com", UserRole.ADMIN, true);
        actor();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Boolean> a = pool.submit(() -> attemptDisable(go, first));
            Future<Boolean> b = pool.submit(() -> attemptDisable(go, second));
            go.countDown();

            boolean disabledFirst = a.get(30, TimeUnit.SECONDS);
            boolean disabledSecond = b.get(30, TimeUnit.SECONDS);

            assertThat(disabledFirst ^ disabledSecond).as("exactly one of the two requests wins").isTrue();
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND enabled = TRUE",
                Integer.class)).isEqualTo(1);
    }

    private boolean attemptDisable(CountDownLatch go, long userId) throws InterruptedException {
        go.await();
        try {
            service.setEnabled(actor(), userId, false);
            return true;
        } catch (AdminRejectedException e) {
            return false;
        }
    }

    // ---- invitations ----------------------------------------------------------------------

    @Test
    void anInvitationLinkPointsAtTheConfiguredBaseUrlAndRedeemsOnlyAsAnInvitation() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        IssuedLink link = service.issueInvitation(boss, "  for Ana ");

        String raw = tokenOf(link, "/register");
        assertThat(tokens.isRedeemable(raw, TokenPurpose.INVITATION)).isTrue();
        assertThat(tokens.isRedeemable(raw, TokenPurpose.PASSWORD_RESET)).isFalse();
        AccountToken stored = tokenRepository.findByTokenHash(TokenCodec.hash(raw)).orElseThrow();
        assertThat(stored.getCreatedBy()).isEqualTo(boss);
        assertThat(stored.getLabel()).isEqualTo("for Ana");
        assertThat(stored.getUserId()).isNull();
        assertThat(link.expiresAt()).isCloseTo(stored.getExpiresAt(), within(1, ChronoUnit.MILLIS));
        assertThat(jdbc.queryForList("SELECT token_hash FROM account_token", String.class)).doesNotContain(raw);
        assertThat(link.toString()).doesNotContain(raw);
    }

    @Test
    void theRawLinkIsNeverAvailableAgainFromTheListings() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink link = service.issueInvitation(boss, "for Ana");
        String raw = tokenOf(link, "/register");

        assertThat(service.pendingInvitations().toString()).doesNotContain(raw);
        assertThat(service.pendingInvitations()).singleElement().satisfies(view -> {
            assertThat(view.id()).isEqualTo(link.id());
            assertThat(view.label()).isEqualTo("for Ana");
            assertThat(view.expiresAt()).isCloseTo(link.expiresAt(), within(1, ChronoUnit.MILLIS));
        });
    }

    @Test
    void anOverlongInvitationLabelIsRejectedAsABadRequest() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        assertThatThrownBy(() -> service.issueInvitation(boss, "x".repeat(101)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pendingInvitationsExcludeRevokedUsedAndExpiredOnesAndRevokingKillsTheLink() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink kept = service.issueInvitation(boss, "kept");
        IssuedLink revoked = service.issueInvitation(boss, "revoked");
        IssuedLink used = service.issueInvitation(boss, "used");
        tokens.redeem(tokenOf(used, "/register"), TokenPurpose.INVITATION);
        tokenRepository.save(AccountToken.invitation("e".repeat(64), boss, "expired", Instant.now().minusSeconds(7200),
                Instant.now().minusSeconds(3600)));

        assertThat(service.revokeInvitation(actor(), revoked.id())).isTrue();

        assertThat(service.pendingInvitations()).extracting(InvitationView::id).containsExactly(kept.id());
        assertThat(tokens.isRedeemable(tokenOf(revoked, "/register"), TokenPurpose.INVITATION)).isFalse();
        assertThat(service.revokeInvitation(actor(), revoked.id())).isFalse();
        assertThat(service.revokeInvitation(actor(), used.id())).isFalse();
        assertThat(service.revokeInvitation(actor(), 987654L)).isFalse();
    }

    // ---- regenerating a pending link ------------------------------------------------------

    @Test
    void regeneratingAnInvitationRevokesTheOldLinkAndIssuesANewOneWithTheSameNote() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink old = service.issueInvitation(boss, "for Ana");
        IssuedLink other = service.issueInvitation(boss, "for Ben");

        IssuedLink fresh = service.regenerateInvitation(actor(), old.id()).orElseThrow();

        assertThat(fresh.id()).isNotEqualTo(old.id());
        assertThat(tokens.isRedeemable(tokenOf(old, "/register"), TokenPurpose.INVITATION)).isFalse();
        assertThat(tokens.isRedeemable(tokenOf(fresh, "/register"), TokenPurpose.INVITATION)).isTrue();
        assertThat(tokens.isRedeemable(tokenOf(other, "/register"), TokenPurpose.INVITATION)).isTrue();
        assertThat(jdbc.queryForObject("SELECT label FROM account_token WHERE id = ?", String.class, fresh.id())).isEqualTo("for Ana");
        assertThat(fresh.expiresAt()).isAfter(old.expiresAt().minusSeconds(1));
        assertThat(service.pendingInvitations()).extracting(InvitationView::id)
                .containsExactlyInAnyOrder(fresh.id(), other.id());
    }

    @Test
    void regeneratingAnInvitationIsAuditedAsRevokedThenIssuedByTheActingAdmin() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink old = service.issueInvitation(boss, null);
        jdbc.update("DELETE FROM account_audit");

        service.regenerateInvitation(actor(), old.id()).orElseThrow();

        assertThat(auditActions()).containsExactly("INVITATION_REVOKED", "INVITATION_ISSUED");
        assertThat(jdbc.queryForList("SELECT actor_user_id FROM account_audit", Long.class)).containsOnly(actor());
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit", Long.class)).containsOnlyNulls();
    }

    @Test
    void regeneratingAnInvitationThatIsNotPendingChangesAndAuditsNothing() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink revoked = service.issueInvitation(boss, "revoked");
        IssuedLink used = service.issueInvitation(boss, "used");
        service.revokeInvitation(boss, revoked.id());
        tokens.redeem(tokenOf(used, "/register"), TokenPurpose.INVITATION);
        AccountToken expired = tokenRepository.save(AccountToken.invitation("e".repeat(64), boss, "expired",
                Instant.now().minusSeconds(7200), Instant.now().minusSeconds(3600)));
        IssuedLink reset = service.issuePasswordReset(boss, account("ana@example.com", UserRole.USER, true));
        jdbc.update("DELETE FROM account_audit");
        Integer before = jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class);

        assertThat(service.regenerateInvitation(actor(), revoked.id())).isEmpty();
        assertThat(service.regenerateInvitation(actor(), used.id())).isEmpty();
        assertThat(service.regenerateInvitation(actor(), expired.getId())).isEmpty();
        assertThat(service.regenerateInvitation(actor(), reset.id())).isEmpty();
        assertThat(service.regenerateInvitation(actor(), 987654L)).isEmpty();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(before);
        assertThat(auditActions()).isEmpty();
        assertThat(tokens.isRedeemable(tokenOf(reset, "/reset"), TokenPurpose.PASSWORD_RESET)).isTrue();
    }

    @Test
    void regeneratingAResetLinkRevokesTheOldOneAndIssuesANewOneForTheSameUser() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        long ben = account("ben@example.com", UserRole.USER, true);
        IssuedLink old = service.issuePasswordReset(boss, ana);
        IssuedLink others = service.issuePasswordReset(boss, ben);
        jdbc.update("DELETE FROM account_audit");

        IssuedLink fresh = service.regeneratePasswordReset(boss, old.id()).orElseThrow();

        assertThat(fresh.id()).isNotEqualTo(old.id());
        assertThat(tokens.isRedeemable(tokenOf(old, "/reset"), TokenPurpose.PASSWORD_RESET)).isFalse();
        assertThat(tokens.isRedeemable(tokenOf(fresh, "/reset"), TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(tokens.isRedeemable(tokenOf(others, "/reset"), TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(jdbc.queryForObject("SELECT user_id FROM account_token WHERE id = ?", Long.class, fresh.id())).isEqualTo(ana);
        assertThat(Duration.between(Instant.now(), fresh.expiresAt())).isBetween(Duration.ofHours(23),
                Duration.ofHours(25));
        assertThat(auditActions()).containsExactly("RESET_REVOKED", "RESET_ISSUED");
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit", Long.class)).containsOnly(ana);
        assertThat(jdbc.queryForList("SELECT actor_user_id FROM account_audit", Long.class)).containsOnly(boss);
    }

    @Test
    void regeneratingAResetLinkThatIsNotPendingChangesAndAuditsNothing() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        IssuedLink revoked = service.issuePasswordReset(boss, ana);
        service.revokePasswordReset(boss, revoked.id());
        IssuedLink used = service.issuePasswordReset(boss, ana);
        tokens.redeem(tokenOf(used, "/reset"), TokenPurpose.PASSWORD_RESET);
        IssuedLink invitation = service.issueInvitation(boss, null);
        jdbc.update("DELETE FROM account_audit");
        Integer before = jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class);

        assertThat(service.regeneratePasswordReset(boss, revoked.id())).isEmpty();
        assertThat(service.regeneratePasswordReset(boss, used.id())).isEmpty();
        assertThat(service.regeneratePasswordReset(boss, invitation.id())).isEmpty();
        assertThat(service.regeneratePasswordReset(boss, 987654L)).isEmpty();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(before);
        assertThat(auditActions()).isEmpty();
        assertThat(tokens.isRedeemable(tokenOf(invitation, "/register"), TokenPurpose.INVITATION)).isTrue();
    }

    @Test
    void regeneratingAResetLinkForANowDisabledUserIsRefusedAndKeepsTheOldLink() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        IssuedLink old = service.issuePasswordReset(boss, ana);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?", ana);
        jdbc.update("DELETE FROM account_audit");
        Integer before = jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class);

        assertThat(rejection(() -> service.regeneratePasswordReset(boss, old.id())).getMessageKey())
                .isEqualTo("admin.error.resetDisabled");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(before);
        assertThat(tokens.isRedeemable(tokenOf(old, "/reset"), TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(auditActions()).isEmpty();
    }

    @Test
    void twoAdminsRegeneratingTheSameInvitationAtOnceLeaveExactlyOneNewLink() throws Exception {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink old = service.issueInvitation(boss, "race");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = List.of(
                    pool.submit(() -> {
                        start.await();
                        return service.regenerateInvitation(boss, old.id()).isPresent();
                    }),
                    pool.submit(() -> {
                        start.await();
                        return service.regenerateInvitation(boss, old.id()).isPresent();
                    }));
            start.countDown();
            int succeeded = 0;
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(service.pendingInvitations()).hasSize(1);
        assertThat(service.pendingInvitations().get(0).id()).isNotEqualTo(old.id());
    }

    // ---- password-reset links -------------------------------------------------------------

    @Test
    void aResetLinkForANormalUserRedeemsOnlyAsAPasswordReset() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);

        IssuedLink link = service.issuePasswordReset(boss, ana);

        String raw = tokenOf(link, "/reset");
        assertThat(tokens.isRedeemable(raw, TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(tokens.isRedeemable(raw, TokenPurpose.INVITATION)).isFalse();
        AccountToken stored = tokenRepository.findByTokenHash(TokenCodec.hash(raw)).orElseThrow();
        assertThat(stored.getUserId()).isEqualTo(ana);
        assertThat(stored.getCreatedBy()).isEqualTo(boss);
        assertThat(Duration.between(Instant.now(), stored.getExpiresAt())).isBetween(Duration.ofHours(23),
                Duration.ofHours(25));
        assertThat(jdbc.queryForList("SELECT token_hash FROM account_token", String.class)).doesNotContain(raw);
    }

    @Test
    void issuingANewResetLinkRevokesTheEarlierPendingOnesOfThatUserOnly() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        long ben = account("ben@example.com", UserRole.USER, true);
        String old = tokenOf(service.issuePasswordReset(boss, ana), "/reset");
        String others = tokenOf(service.issuePasswordReset(boss, ben), "/reset");
        String invitation = tokenOf(service.issueInvitation(boss, null), "/register");

        String fresh = tokenOf(service.issuePasswordReset(boss, ana), "/reset");

        assertThat(tokens.isRedeemable(old, TokenPurpose.PASSWORD_RESET)).isFalse();
        assertThat(tokens.isRedeemable(fresh, TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(tokens.isRedeemable(others, TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(tokens.isRedeemable(invitation, TokenPurpose.INVITATION)).isTrue();
    }

    @Test
    void aResetLinkCanNeverBeIssuedForAnAdminOrForOneself() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long other = account("other@example.com", UserRole.ADMIN, true);
        long disabledAdmin = account("old@example.com", UserRole.ADMIN, false);

        for (long target : new long[] {other, boss, disabledAdmin}) {
            assertThat(rejection(() -> service.issuePasswordReset(boss, target)).getMessageKey())
                    .isEqualTo("admin.error.resetNotAllowed");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
    }

    @Test
    void aResetLinkForAnUnknownUserIsNotFoundAndLeavesNothingBehind() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        assertThatThrownBy(() -> service.issuePasswordReset(boss, 987654L)).isInstanceOf(NoSuchElementException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
    }

    @Test
    void pendingResetsShowTheTargetEmailAndCanBeRevoked() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        IssuedLink link = service.issuePasswordReset(boss, ana);
        String raw = tokenOf(link, "/reset");

        assertThat(service.pendingPasswordResets()).singleElement().satisfies(view -> {
            assertThat(view.id()).isEqualTo(link.id());
            assertThat(view.userEmail()).isEqualTo("ana@example.com");
            assertThat(view.expiresAt()).isCloseTo(link.expiresAt(), within(1, ChronoUnit.MILLIS));
        });
        assertThat(service.pendingPasswordResets().toString()).doesNotContain(raw);

        assertThat(service.revokePasswordReset(actor(), link.id())).isTrue();

        assertThat(service.pendingPasswordResets()).isEmpty();
        assertThat(tokens.isRedeemable(raw, TokenPurpose.PASSWORD_RESET)).isFalse();
        assertThat(service.revokePasswordReset(actor(), link.id())).isFalse();
    }

    @Test
    void revokingAnInvitationIdAsAResetChangesNothing() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink invitation = service.issueInvitation(boss, null);

        assertThat(service.revokePasswordReset(actor(), invitation.id())).isFalse();
        assertThat(tokens.isRedeemable(tokenOf(invitation, "/register"), TokenPurpose.INVITATION)).isTrue();
    }

    // ---- disabled targets -----------------------------------------------------------------

    @Test
    void aResetLinkIsRefusedForADisabledUser() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long off = account("off@example.com", UserRole.USER, false);

        assertThat(rejection(() -> service.issuePasswordReset(boss, off)).getMessageKey())
                .isEqualTo("admin.error.resetDisabled");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
        assertThat(auditActions()).isEmpty();
    }

    // ---- the audit trail ------------------------------------------------------------------

    private List<String> auditActions() {
        return jdbc.queryForList("SELECT action FROM account_audit ORDER BY id", String.class);
    }

    @Test
    void enablingAndDisablingAreAuditedWithActorAndTarget() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);

        service.setEnabled(boss, ana, false);
        service.setEnabled(boss, ana, true);

        assertThat(auditActions()).containsExactly("USER_DISABLED", "USER_ENABLED");
        assertThat(jdbc.queryForList("SELECT actor_user_id FROM account_audit", Long.class)).containsOnly(boss);
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit", Long.class)).containsOnly(ana);
    }

    @Test
    void aRefusedDisableLeavesNoAuditEntry() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        rejection(() -> service.setEnabled(boss, boss, false));

        assertThat(auditActions()).isEmpty();
    }

    @Test
    void invitationsAreAuditedWhenIssuedAndWhenRevokedButNotWhenRevokingChangesNothing() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink link = service.issueInvitation(boss, "for Ana");

        assertThat(service.revokeInvitation(boss, link.id())).isTrue();
        assertThat(service.revokeInvitation(boss, link.id())).isFalse();
        assertThat(service.revokeInvitation(boss, 987654L)).isFalse();

        assertThat(auditActions()).containsExactly("INVITATION_ISSUED", "INVITATION_REVOKED");
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit", Long.class))
                .containsOnlyNulls();
    }

    @Test
    void invitationEntriesKeepAReferenceNeverTheNote() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink link = service.issueInvitation(boss, "  Ana  ");
        IssuedLink bare = service.issueInvitation(boss, null);

        service.revokeInvitation(boss, link.id());

        assertThat(jdbc.queryForList("SELECT action || ':' || detail FROM account_audit ORDER BY id", String.class))
                .containsExactly("INVITATION_ISSUED:invitation:" + link.id(),
                        "INVITATION_ISSUED:invitation:" + bare.id(), "INVITATION_REVOKED:invitation:" + link.id());
        assertThat(jdbc.queryForList("SELECT detail FROM account_audit", String.class)).noneMatch(d -> d.contains("Ana"));
    }

    @Test
    void regeneratingAnInvitationReferencesTheOldAndTheNewOne() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink old = service.issueInvitation(boss, "Ana");
        jdbc.update("DELETE FROM account_audit");

        IssuedLink fresh = service.regenerateInvitation(boss, old.id()).orElseThrow();

        assertThat(jdbc.queryForList("SELECT detail FROM account_audit ORDER BY id", String.class))
                .containsExactly("invitation:" + old.id(), "invitation:" + fresh.id());
    }

    private long contactRequest(String name) {
        jdbc.update("INSERT INTO contact_request (name, contact, current_methods, wish, locale, created_at)"
                + " VALUES (?, 'x@example.org', 'NONE', 'y', 'es', NOW())", name);
        return jdbc.queryForObject("SELECT id FROM contact_request WHERE name = ?", Long.class, name);
    }

    @Test
    void recentActivityResolvesNamesFromTheLiveRowsAndMarksDeletedOnes() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink kept = service.issueInvitation(boss, "Ana");
        IssuedLink noted = service.issueInvitation(boss, null);
        IssuedLink deleted = service.issueInvitation(boss, "Ben");
        jdbc.update("UPDATE contact_request SET handled_at = NULL");
        long lucia = contactRequest("Lucía");
        long gone = contactRequest("Gone");
        jdbc.update("INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)"
                + " VALUES (NULL, NULL, 'REQUEST_RECEIVED', 'request:" + lucia + "', NOW()),"
                + " (NULL, NULL, 'REQUEST_RECEIVED', 'request:" + gone + "', NOW())");
        jdbc.update("DELETE FROM contact_request WHERE id = ?", gone);
        jdbc.update("DELETE FROM account_token WHERE id = ?", deleted.id());

        List<AdminAccountService.ActivityView> activity = service.recentActivity();

        assertThat(activity).filteredOn(e -> ("invitation:" + kept.id()).equals(e.detail()))
                .extracting(AdminAccountService.ActivityView::name).containsOnly("Ana");
        assertThat(activity).filteredOn(e -> ("invitation:" + noted.id()).equals(e.detail()))
                .allSatisfy(e -> {
                    assertThat(e.name()).isNull();
                    assertThat(e.gone()).isFalse();
                    assertThat(e.textKey()).isEqualTo("admin.activity.text.INVITATION_ISSUED.nolabel");
                });
        assertThat(activity).filteredOn(e -> ("invitation:" + deleted.id()).equals(e.detail()))
                .allSatisfy(e -> {
                    assertThat(e.gone()).isTrue();
                    assertThat(e.textKey()).isEqualTo("admin.activity.text.INVITATION_ISSUED.gone");
                });
        assertThat(activity).filteredOn(e -> ("request:" + lucia).equals(e.detail()))
                .extracting(AdminAccountService.ActivityView::name).containsOnly("Lucía");
        assertThat(activity).filteredOn(e -> ("request:" + gone).equals(e.detail()))
                .allSatisfy(e -> {
                    assertThat(e.gone()).isTrue();
                    assertThat(e.textKey()).isEqualTo("admin.activity.text.REQUEST_RECEIVED.gone");
                });
        assertThat(activity.stream().filter(entry -> entry.actorEmail() == null)).hasSize(2);
    }

    @Test
    void anOldFreeTextDetailFallsBackToThePlainTitleInsteadOfBeingShown() {
        jdbc.update("INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)"
                + " VALUES (NULL, NULL, 'REQUEST_RECEIVED', 'Lucía', NOW())");

        assertThat(service.recentActivity()).singleElement().satisfies(entry -> {
            assertThat(entry.textKey()).isEqualTo("admin.activity.action.REQUEST_RECEIVED");
            assertThat(entry.name()).isNull();
        });
    }

    @Test
    void theActivityNamesAreResolvedWithAFixedNumberOfQueriesNotOnePerRow() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        for (int i = 0; i < 20; i++) {
            service.issueInvitation(boss, "Person " + i);
        }
        AccountTokenService spyTokens = Mockito.spy(tokens);
        AdminAccountService counted = new AdminAccountService(users, spyTokens, audit,
                new AccountAuditRecorder(audit, Clock.systemUTC()), contactRequests, revoker, transactionManager,
                BASE_URL, false);

        counted.recentActivity();

        verify(spyTokens, Mockito.times(1)).findInvitations(org.mockito.ArgumentMatchers.anyCollection());
    }

    @Test
    void resetLinksAreAuditedWithTheTargetWhenIssuedAndWhenRevoked() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        IssuedLink link = service.issuePasswordReset(boss, ana);

        assertThat(service.revokePasswordReset(boss, link.id())).isTrue();
        assertThat(service.revokePasswordReset(boss, link.id())).isFalse();

        assertThat(auditActions()).containsExactly("RESET_ISSUED", "RESET_REVOKED");
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit", Long.class)).containsOnly(ana);
    }

    @Test
    void aRefusedResetLeavesNoAuditEntry() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long other = account("other@example.com", UserRole.ADMIN, true);

        rejection(() -> service.issuePasswordReset(boss, other));

        assertThat(auditActions()).isEmpty();
    }

    @Test
    void theAuditTrailNeverHoldsATokenOrALink() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        String invitation = tokenOf(service.issueInvitation(boss, "x"), "/register");
        String reset = tokenOf(service.issuePasswordReset(boss, ana), "/reset");

        String dump = String.join("|", jdbc.queryForList(
                "SELECT CAST(id AS VARCHAR) || actor_user_id || action || created_at FROM account_audit", String.class));
        assertThat(dump).doesNotContain(invitation).doesNotContain(reset).doesNotContain("token").doesNotContain("http");
        assertThat(service.recentActivity().toString()).doesNotContain(invitation).doesNotContain(reset);
    }

    @Test
    void recentActivityShowsEmailsNewestFirstAndAtMostFifty() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        service.issueInvitation(boss, null);
        for (int i = 0; i < 55; i++) {
            service.setEnabled(boss, ana, i % 2 == 1);
        }

        List<AdminAccountService.ActivityView> activity = service.recentActivity();

        assertThat(activity).hasSize(50);
        assertThat(activity.get(0).actorEmail()).isEqualTo("boss@example.com");
        assertThat(activity.get(0).targetEmail()).isEqualTo("ana@example.com");
        assertThat(activity.get(0).action()).isEqualTo(com.misfinanzas.expensetracker.domain.AuditAction.USER_DISABLED);
        assertThat(activity).extracting(AdminAccountService.ActivityView::createdAt).isSortedAccordingTo(
                java.util.Comparator.reverseOrder());
    }

    private void searchFixture() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana.lopez@example.com", UserRole.USER, true);
        long ben = account("ben_x@example.com", UserRole.USER, true);
        service.issueInvitation(boss, null);
        service.setEnabled(boss, ana, false);
        service.setEnabled(boss, ben, false);
        service.setEnabled(boss, ben, true);
    }

    private long idOf(String email) {
        return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    }

    @Test
    void searchingByAnIdMatchesTheActorOrTheTarget() {
        searchFixture();

        assertThat(service.recentActivity(String.valueOf(idOf("ana.lopez@example.com")))).hasSize(1)
                .allSatisfy(e -> assertThat(e.targetEmail()).isEqualTo("ana.lopez@example.com"));
        assertThat(service.recentActivity(String.valueOf(idOf("boss@example.com")))).hasSize(4);
        assertThat(service.recentActivity(" " + idOf("ben_x@example.com") + " ")).hasSize(2);
        assertThat(service.recentActivity("999999")).isEmpty();
    }

    @Test
    void searchingByAnEmailFragmentIsCaseInsensitiveOnActorAndTarget() {
        searchFixture();

        assertThat(service.recentActivity("LOPEZ")).hasSize(1);
        assertThat(service.recentActivity("boss@")).hasSize(4);
        assertThat(service.recentActivity("example.com")).hasSize(4);
        assertThat(service.recentActivity("nobody")).isEmpty();
    }

    @Test
    void wildcardsInTheSearchMatchLiterally() {
        searchFixture();

        assertThat(service.recentActivity("%")).isEmpty();
        assertThat(service.recentActivity("_")).hasSize(2); // only ben_x@ has an underscore
        assertThat(service.recentActivity("a_a")).isEmpty();
        assertThat(service.recentActivity("!")).isEmpty();
    }

    @Test
    void aBlankSearchKeepsTheFullList() {
        searchFixture();

        assertThat(service.recentActivity(null)).hasSize(4);
        assertThat(service.recentActivity("   ")).hasSize(4);
    }

    @Test
    void anOverlongSearchIsTruncatedNotRejected() {
        searchFixture();

        assertThat(service.recentActivity("x".repeat(5000))).isEmpty();
        assertThat(service.recentActivity("9".repeat(5000))).isEmpty(); // digits too big for an id match nothing
    }

    @Test
    void searchKeepsTheLimitOfFiftyAndTheNewestFirstOrder() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);
        for (int i = 0; i < 55; i++) {
            service.setEnabled(boss, ana, i % 2 == 1);
        }

        List<AdminAccountService.ActivityView> found = service.recentActivity("ana@");

        assertThat(found).hasSize(50);
        assertThat(found).extracting(AdminAccountService.ActivityView::createdAt).isSortedAccordingTo(
                java.util.Comparator.reverseOrder());
    }

    @Test
    void anInvitationActivityHasNoTargetEmail() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        service.issueInvitation(boss, null);

        assertThat(service.recentActivity()).singleElement().satisfies(entry -> {
            assertThat(entry.targetEmail()).isNull();
            assertThat(entry.action()).isEqualTo(com.misfinanzas.expensetracker.domain.AuditAction.INVITATION_ISSUED);
        });
    }

    @Test
    void theActivityViewCarriesOnlyEmailsActionShortDetailAndTime() {
        assertThat(Arrays.stream(AdminAccountService.ActivityView.class.getRecordComponents())
                .map(RecordComponent::getName))
                .containsExactlyInAnyOrder("actorEmail", "targetEmail", "action", "detail", "name", "gone", "createdAt");
    }

    // ---- the base URL ---------------------------------------------------------------------

    @Test
    void aTrailingSlashOnTheBaseUrlIsDropped() {
        AdminAccountService slashed = serviceFor(BASE_URL + "/");
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        assertThat(slashed.issueInvitation(boss, null).url()).startsWith(BASE_URL + "/register?token=");
    }

    @Test
    void aBaseUrlWithAPathPrefixIsKept() {
        AdminAccountService prefixed = serviceFor("https://example.org/finanzas/");
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        assertThat(prefixed.issueInvitation(boss, null).url()).startsWith("https://example.org/finanzas/register?token=");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "finanzas.example.org", "/relative", "ftp://example.org", "javascript:alert(1)",
            "https://", "https://example.org?x=1", "https://example.org/#frag", "https://user:pw@example.org",
            "https://exa mple.org"})
    void anUnusableBaseUrlFailsFastWithoutEchoingIt(String baseUrl) {
        assertThatThrownBy(() -> serviceFor(baseUrl))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.public-base-url")
                .hasMessageNotContaining("pw")
                .hasMessageNotContaining("javascript");
    }

    @Test
    void aMissingBaseUrlFailsFastAndSaysHowToSetIt() {
        for (String missing : new String[] {null, "", "   "}) {
            assertThatThrownBy(() -> serviceFor(missing)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("APP_PUBLIC_BASE_URL").hasMessageContaining("app.public-base-url")
                    .hasMessageContaining("13.11");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8080", "http://localhost", "http://127.0.0.1:9201", "http://127.1.2.3",
            "http://[::1]:8080", "https://finanzas.example.org", "https://localhost:8443"})
    void httpIsAcceptedOnlyForLoopbackAndHttpsAlways(String baseUrl) {
        assertThatCode(() -> serviceFor(baseUrl)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://finanzas.example.org", "http://192.168.1.20:8080", "http://localhost.evil.com",
            "http://127.0.0.1.evil.com", "http://10.0.0.5", "http://[2001:db8::1]"})
    void plainHttpIsRejectedForAnyOtherHost(String baseUrl) {
        assertThatThrownBy(() -> serviceFor(baseUrl)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8080", "http://127.0.0.1:9201", "http://[::1]"})
    void underTheProdProfileEvenLoopbackNeedsHttps(String baseUrl) {
        assertThatThrownBy(() -> serviceFor(baseUrl, true)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https");
        assertThatCode(() -> serviceFor("https://finanzas.example.org", true)).doesNotThrowAnyException();
    }

    // ---- the link an admin sends by email -------------------------------------------------

    @Test
    void aPendingInvitationLinkIsRecognisedWithItsExpiry() {
        long boss = actor();
        IssuedLink issued = service.issueInvitation(boss, "for Ana");

        assertThat(service.pendingInvitationLink(issued.id(), issued.url()))
                .hasValueSatisfying(found -> {
                    assertThat(found.id()).isEqualTo(issued.id());
                    assertThat(found.url()).isEqualTo(issued.url());
                    assertThat(found.expiresAt()).isCloseTo(issued.expiresAt(), within(1, ChronoUnit.SECONDS));
                });
    }

    @Test
    void aLinkThatBelongsToAnotherInvitationOrAnotherKindOfLinkIsNotRecognised() {
        long boss = actor();
        long ana = account("ana@example.com", UserRole.USER, true);
        IssuedLink first = service.issueInvitation(boss, "first");
        IssuedLink second = service.issueInvitation(boss, "second");
        IssuedLink reset = service.issuePasswordReset(boss, ana);

        assertThat(service.pendingInvitationLink(first.id(), second.url())).isEmpty();
        assertThat(service.pendingInvitationLink(reset.id(), reset.url())).isEmpty();
        assertThat(service.pendingInvitationLink(first.id(), "https://evil.example.net/register?token="
                + tokenOf(first, "/register"))).isEmpty();
        assertThat(service.pendingInvitationLink(first.id(), BASE_URL + "/register?token=nope")).isEmpty();
        assertThat(service.pendingInvitationLink(first.id(), null)).isEmpty();
    }

    @Test
    void aRevokedOrReplacedInvitationLinkIsNoLongerRecognised() {
        long boss = actor();
        IssuedLink revoked = service.issueInvitation(boss, "revoked");
        IssuedLink replaced = service.issueInvitation(boss, "replaced");
        service.revokeInvitation(boss, revoked.id());
        service.regenerateInvitation(boss, replaced.id());

        assertThat(service.pendingInvitationLink(revoked.id(), revoked.url())).isEmpty();
        assertThat(service.pendingInvitationLink(replaced.id(), replaced.url())).isEmpty();
    }
}
