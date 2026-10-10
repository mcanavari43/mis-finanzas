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
}
