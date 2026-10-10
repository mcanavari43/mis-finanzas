package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** V7 account_token through JPA, and the atomic conditional redemption, on H2 in PostgreSQL mode. */
@SpringBootTest
@Transactional
class AccountTokenRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-10-10T10:00:00Z");
    private static final String HASH = "a".repeat(64);

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private long admin;

    @BeforeEach
    void createAdmin() {
        admin = Owners.create(users, "admin@example.com");
    }

    private AccountToken invitation(String hash, Instant expiresAt) {
        return tokens.save(AccountToken.invitation(hash, admin, "for Ana", NOW.minusSeconds(60), expiresAt));
    }

    private void flush() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void anInvitationRoundTripsAndIsFoundByItsHash() {
        invitation(HASH, NOW.plusSeconds(3600));
        flush();

        AccountToken loaded = tokens.findByTokenHash(HASH).orElseThrow();
        assertThat(loaded.getPurpose()).isEqualTo(TokenPurpose.INVITATION);
        assertThat(loaded.getUserId()).isNull();
        assertThat(loaded.getCreatedBy()).isEqualTo(admin);
        assertThat(loaded.getLabel()).isEqualTo("for Ana");
        assertThat(loaded.getExpiresAt()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(loaded.getUsedAt()).isNull();
        assertThat(loaded.getRevokedAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT purpose FROM account_token WHERE token_hash = ?", String.class, HASH))
                .isEqualTo("INVITATION");
        assertThat(tokens.findByTokenHash("b".repeat(64))).isEmpty();
    }

    @Test
    void toStringDoesNotExposeTheHash() {
        AccountToken token = invitation(HASH, NOW.plusSeconds(3600));

        assertThat(token.toString()).doesNotContain(HASH);
    }

    @Test
    void redeemingAValidTokenMarksItUsedAndChangesExactlyOneRow() {
        invitation(HASH, NOW.plusSeconds(3600));

        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isEqualTo(1);

        assertThat(tokens.findByTokenHash(HASH).orElseThrow().getUsedAt()).isEqualTo(NOW);
    }

    @Test
    void aTokenCanBeRedeemedOnlyOnce() {
        invitation(HASH, NOW.plusSeconds(3600));

        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isEqualTo(1);
        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW.plusSeconds(1))).isZero();
    }

    @Test
    void anExpiredTokenCannotBeRedeemed() {
        invitation(HASH, NOW.minusSeconds(1));

        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isZero();
    }

    @Test
    void aTokenExpiringExactlyNowCannotBeRedeemed() {
        invitation(HASH, NOW);

        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isZero();
    }

    @Test
    void aRevokedTokenCannotBeRedeemed() {
        AccountToken token = invitation(HASH, NOW.plusSeconds(3600));

        assertThat(tokens.revokeInvitation(token.getId(), NOW)).isEqualTo(1);

        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isZero();
    }

    @Test
    void aTokenOfAnotherPurposeCannotBeRedeemedAsAnInvitation() {
        long target = Owners.create(users, "ben@example.com");
        tokens.save(AccountToken.passwordReset(HASH, target, admin, NOW.minusSeconds(60), NOW.plusSeconds(3600)));

        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isZero();
        assertThat(tokens.redeem(HASH, TokenPurpose.PASSWORD_RESET, NOW)).isEqualTo(1);
    }

    @Test
    void anUnknownHashRedeemsNothing() {
        invitation(HASH, NOW.plusSeconds(3600));

        assertThat(tokens.redeem("c".repeat(64), TokenPurpose.INVITATION, NOW)).isZero();
    }

    @Test
    void redeemableMirrorsTheRedeemConditionsWithoutConsumingTheToken() {
        invitation(HASH, NOW.plusSeconds(3600));
        invitation("d".repeat(64), NOW.minusSeconds(1));

        assertThat(tokens.isRedeemable(HASH, TokenPurpose.INVITATION, NOW)).isTrue();
        assertThat(tokens.isRedeemable(HASH, TokenPurpose.PASSWORD_RESET, NOW)).isFalse();
        assertThat(tokens.isRedeemable("d".repeat(64), TokenPurpose.INVITATION, NOW)).isFalse();
        assertThat(tokens.isRedeemable("e".repeat(64), TokenPurpose.INVITATION, NOW)).isFalse();
        assertThat(tokens.redeem(HASH, TokenPurpose.INVITATION, NOW)).isEqualTo(1);
        assertThat(tokens.isRedeemable(HASH, TokenPurpose.INVITATION, NOW)).isFalse();
    }

    @Test
    void revokingTwiceOrAfterUseChangesNothing() {
        AccountToken fresh = invitation(HASH, NOW.plusSeconds(3600));
        AccountToken used = invitation("f".repeat(64), NOW.plusSeconds(3600));
        tokens.redeem("f".repeat(64), TokenPurpose.INVITATION, NOW);

        assertThat(tokens.revokeInvitation(fresh.getId(), NOW)).isEqualTo(1);
        assertThat(tokens.revokeInvitation(fresh.getId(), NOW.plusSeconds(5))).isZero();
        assertThat(tokens.revokeInvitation(used.getId(), NOW)).isZero();
        assertThat(tokens.revokeInvitation(987654L, NOW)).isZero();
    }

    @Test
    void revokingOnlyAppliesToInvitations() {
        long target = Owners.create(users, "ben@example.com");
        AccountToken reset = tokens.save(
                AccountToken.passwordReset(HASH, target, admin, NOW.minusSeconds(60), NOW.plusSeconds(3600)));

        assertThat(tokens.revokeInvitation(reset.getId(), NOW)).isZero();
    }

    @Test
    void pendingTokensAreTheUnusedUnrevokedUnexpiredOnesOfThePurposeNewestFirst() {
        AccountToken older = tokens.save(AccountToken.invitation("1".repeat(64), admin, "older", NOW.minusSeconds(300),
                NOW.plusSeconds(3600)));
        AccountToken newer = tokens.save(AccountToken.invitation("2".repeat(64), admin, "newer", NOW.minusSeconds(60),
                NOW.plusSeconds(3600)));
        AccountToken revoked = invitation("3".repeat(64), NOW.plusSeconds(3600));
        invitation("4".repeat(64), NOW.plusSeconds(3600));
        invitation("5".repeat(64), NOW.minusSeconds(1));
        long target = Owners.create(users, "ben@example.com");
        tokens.save(AccountToken.passwordReset("6".repeat(64), target, admin, NOW.minusSeconds(60),
                NOW.plusSeconds(3600)));
        tokens.revokeInvitation(revoked.getId(), NOW);
        tokens.redeem("4".repeat(64), TokenPurpose.INVITATION, NOW);

        assertThat(tokens.findPending(TokenPurpose.INVITATION, NOW)).extracting(AccountToken::getId)
                .containsExactly(newer.getId(), older.getId());
        assertThat(tokens.findPending(TokenPurpose.PASSWORD_RESET, NOW)).extracting(AccountToken::getUserId)
                .containsExactly(target);
    }

    @Test
    void revokingPendingResetsAffectsOnlyThatUsersPendingResets() {
        long ben = Owners.create(users, "ben@example.com");
        long eva = Owners.create(users, "eva@example.com");
        tokens.save(AccountToken.passwordReset("1".repeat(64), ben, admin, NOW.minusSeconds(60), NOW.plusSeconds(3600)));
        tokens.save(AccountToken.passwordReset("2".repeat(64), ben, admin, NOW.minusSeconds(30), NOW.plusSeconds(3600)));
        tokens.save(AccountToken.passwordReset("3".repeat(64), eva, admin, NOW.minusSeconds(30), NOW.plusSeconds(3600)));
        tokens.save(AccountToken.passwordReset("4".repeat(64), ben, admin, NOW.minusSeconds(90), NOW.plusSeconds(3600)));
        tokens.redeem("4".repeat(64), TokenPurpose.PASSWORD_RESET, NOW);
        invitation("5".repeat(64), NOW.plusSeconds(3600));

        assertThat(tokens.revokePendingResets(ben, NOW)).isEqualTo(2);
        assertThat(tokens.revokePendingResets(ben, NOW)).isZero();

        assertThat(tokens.isRedeemable("1".repeat(64), TokenPurpose.PASSWORD_RESET, NOW)).isFalse();
        assertThat(tokens.isRedeemable("2".repeat(64), TokenPurpose.PASSWORD_RESET, NOW)).isFalse();
        assertThat(tokens.isRedeemable("3".repeat(64), TokenPurpose.PASSWORD_RESET, NOW)).isTrue();
        assertThat(tokens.isRedeemable("5".repeat(64), TokenPurpose.INVITATION, NOW)).isTrue();
    }

    @Test
    void revokingAResetByIdAppliesOnlyToPendingResets() {
        long ben = Owners.create(users, "ben@example.com");
        AccountToken reset = tokens.save(
                AccountToken.passwordReset(HASH, ben, admin, NOW.minusSeconds(60), NOW.plusSeconds(3600)));
        AccountToken invitation = invitation("7".repeat(64), NOW.plusSeconds(3600));

        assertThat(tokens.revokePasswordReset(invitation.getId(), NOW)).isZero();
        assertThat(tokens.revokePasswordReset(reset.getId(), NOW)).isEqualTo(1);
        assertThat(tokens.revokePasswordReset(reset.getId(), NOW)).isZero();
        assertThat(tokens.revokePasswordReset(987654L, NOW)).isZero();
        assertThat(tokens.isRedeemable(HASH, TokenPurpose.PASSWORD_RESET, NOW)).isFalse();
    }
}
