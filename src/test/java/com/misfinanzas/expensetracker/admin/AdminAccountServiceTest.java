package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.admin.AdminAccountService.InvitationView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.ResetView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.UserView;
import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.security.TokenCodec;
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

    private SessionRevoker revoker;
    private AdminAccountService service;

    @BeforeEach
    void setUp() {
        cleanUp();
        revoker = Mockito.mock(SessionRevoker.class);
        service = new AdminAccountService(users, tokens, revoker, transactionManager, BASE_URL);
    }

    @AfterEach
    void cleanUp() {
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
                .containsExactlyInAnyOrder("id", "userEmail", "createdAt", "expiresAt");
        assertThat(Arrays.stream(InvitationView.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactlyInAnyOrder("id", "label", "createdAt", "expiresAt");
    }

    // ---- enabling and disabling -----------------------------------------------------------

    @Test
    void disablingAUserPersistsItAndKillsItsSessionsAndRememberMeTokens() {
        account("boss@example.com", UserRole.ADMIN, true);
        long ana = account("ana@example.com", UserRole.USER, true);

        service.setEnabled(ana, false);

        assertThat(enabled(ana)).isFalse();
        verify(revoker).revokeAll(Mockito.eq(ana), Mockito.eq("ana@example.com"), isNull());
    }

    @Test
    void enablingAUserPersistsItWithoutRevokingAnything() {
        long ana = account("ana@example.com", UserRole.USER, false);

        service.setEnabled(ana, true);

        assertThat(enabled(ana)).isTrue();
        verify(revoker, never()).revokeAll(anyLong(), anyString(), Mockito.any());
    }

    @Test
    void theOnlyEnabledAdminCannotDisableThemselves() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        account("ana@example.com", UserRole.USER, true);

        AdminRejectedException rejected = rejection(() -> service.setEnabled(boss, false));

        assertThat(rejected.getMessageKey()).isEqualTo("admin.error.lastAdmin");
        assertThat(enabled(boss)).isTrue();
        verify(revoker, never()).revokeAll(anyLong(), anyString(), Mockito.any());
    }

    @Test
    void anAdminCanDisableAnotherAdminButNotTheLastOne() {
        long first = account("first@example.com", UserRole.ADMIN, true);
        long second = account("second@example.com", UserRole.ADMIN, true);

        service.setEnabled(second, false);

        assertThat(enabled(second)).isFalse();
        assertThat(rejection(() -> service.setEnabled(first, false)).getMessageKey())
                .isEqualTo("admin.error.lastAdmin");
        assertThat(enabled(first)).isTrue();
    }

    @Test
    void adminsThatAreAlreadyDisabledDoNotCountAsEnabled() {
        long active = account("active@example.com", UserRole.ADMIN, true);
        account("gone@example.com", UserRole.ADMIN, false);

        assertThat(rejection(() -> service.setEnabled(active, false)).getMessageKey())
                .isEqualTo("admin.error.lastAdmin");
        assertThat(enabled(active)).isTrue();
    }

    @Test
    void aDisabledAdminCanBeEnabledAgainAndThenOneOfTwoCanBeDisabled() {
        long first = account("first@example.com", UserRole.ADMIN, true);
        long second = account("second@example.com", UserRole.ADMIN, false);

        service.setEnabled(second, true);
        service.setEnabled(first, false);

        assertThat(enabled(first)).isFalse();
        assertThat(enabled(second)).isTrue();
    }

    @Test
    void disablingAnUnknownUserIsNotFound() {
        assertThatThrownBy(() -> service.setEnabled(987654L, false)).isInstanceOf(NoSuchElementException.class);
        verify(revoker, never()).revokeAll(anyLong(), anyString(), Mockito.any());
    }

    @Test
    void twoAdminsDisablingEachOtherAtTheSameTimeNeverLeaveNoneEnabled() throws Exception {
        long first = account("first@example.com", UserRole.ADMIN, true);
        long second = account("second@example.com", UserRole.ADMIN, true);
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
            service.setEnabled(userId, false);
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

        assertThat(service.revokeInvitation(revoked.id())).isTrue();

        assertThat(service.pendingInvitations()).extracting(InvitationView::id).containsExactly(kept.id());
        assertThat(tokens.isRedeemable(tokenOf(revoked, "/register"), TokenPurpose.INVITATION)).isFalse();
        assertThat(service.revokeInvitation(revoked.id())).isFalse();
        assertThat(service.revokeInvitation(used.id())).isFalse();
        assertThat(service.revokeInvitation(987654L)).isFalse();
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

        assertThat(service.revokePasswordReset(link.id())).isTrue();

        assertThat(service.pendingPasswordResets()).isEmpty();
        assertThat(tokens.isRedeemable(raw, TokenPurpose.PASSWORD_RESET)).isFalse();
        assertThat(service.revokePasswordReset(link.id())).isFalse();
    }

    @Test
    void revokingAnInvitationIdAsAResetChangesNothing() {
        long boss = account("boss@example.com", UserRole.ADMIN, true);
        IssuedLink invitation = service.issueInvitation(boss, null);

        assertThat(service.revokePasswordReset(invitation.id())).isFalse();
        assertThat(tokens.isRedeemable(tokenOf(invitation, "/register"), TokenPurpose.INVITATION)).isTrue();
    }

    // ---- the base URL ---------------------------------------------------------------------

    @Test
    void aTrailingSlashOnTheBaseUrlIsDropped() {
        AdminAccountService slashed = new AdminAccountService(users, tokens, revoker, transactionManager, BASE_URL + "/");
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        assertThat(slashed.issueInvitation(boss, null).url()).startsWith(BASE_URL + "/register?token=");
    }

    @Test
    void aBaseUrlWithAPathPrefixIsKept() {
        AdminAccountService prefixed = new AdminAccountService(users, tokens, revoker, transactionManager, "https://example.org/finanzas/");
        long boss = account("boss@example.com", UserRole.ADMIN, true);

        assertThat(prefixed.issueInvitation(boss, null).url()).startsWith("https://example.org/finanzas/register?token=");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "finanzas.example.org", "/relative", "ftp://example.org", "javascript:alert(1)",
            "https://", "https://example.org?x=1", "https://example.org/#frag", "https://user:pw@example.org",
            "https://exa mple.org"})
    void anUnusableBaseUrlFailsFastWithoutEchoingIt(String baseUrl) {
        assertThatThrownBy(() -> new AdminAccountService(users, tokens, revoker, transactionManager, baseUrl))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.public-base-url")
                .hasMessageNotContaining("pw")
                .hasMessageNotContaining("javascript");
    }

    @Test
    void aNullBaseUrlFailsFast() {
        assertThatCode(() -> new AdminAccountService(users, tokens, revoker, transactionManager, null)).isInstanceOf(IllegalStateException.class).hasMessageContaining("app.public-base-url");
    }
}
