package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.IngestToken;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class IngestTokenRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-10-10T10:00:00Z");
    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");

    @Autowired
    private IngestTokenRepository tokens;

    @Autowired
    private IngestTokenLookupRepository lookup;

    @Autowired
    private UserRepository users;

    @Autowired
    private TestEntityManager em;

    private long owner;
    private long other;

    @BeforeEach
    void createOwners() {
        owner = Owners.create(users, "a@example.com");
        other = Owners.create(users, "b@example.com");
    }

    private IngestToken save(long userId, String hash, String label, Instant createdAt) {
        return tokens.save(new IngestToken(userId, hash, label, "es", "Europe/Rome", createdAt));
    }

    private static String hash(char c) {
        return String.valueOf(c).repeat(64);
    }

    @Test
    void theListIsScopedToTheUserWithActiveFirstThenRevokedNewestFirst() {
        IngestToken oldActive = save(owner, hash('a'), "old active", T0);
        IngestToken newActive = save(owner, hash('b'), "new active", T0.plusSeconds(60));
        IngestToken revoked = save(owner, hash('c'), "revoked", T0.plusSeconds(120));
        save(other, hash('d'), "someone else", T0);
        tokens.revoke(revoked.getId(), owner, NOW);

        List<IngestToken> list = tokens.listByUserId(owner);

        assertThat(list).extracting(IngestToken::getLabel).containsExactly("new active", "old active", "revoked");
        assertThat(list).extracting(IngestToken::getId).contains(oldActive.getId(), newActive.getId());
    }

    @Test
    void countsOnlyTheActiveTokensOfTheUser() {
        save(owner, hash('a'), "one", T0);
        IngestToken two = save(owner, hash('b'), "two", T0);
        save(other, hash('c'), "other", T0);
        tokens.revoke(two.getId(), owner, NOW);

        assertThat(tokens.countByUserIdAndRevokedAtIsNull(owner)).isEqualTo(1);
        assertThat(tokens.countByUserIdAndRevokedAtIsNull(other)).isEqualTo(1);
    }

    @Test
    void findsATokenByIdOnlyForItsOwner() {
        IngestToken mine = save(owner, hash('a'), "mine", T0);

        assertThat(tokens.findByIdAndUserId(mine.getId(), owner)).isPresent();
        assertThat(tokens.findByIdAndUserId(mine.getId(), other)).isEmpty();
    }

    @Test
    void revokeIsScopedByUserAndHappensOnce() {
        IngestToken mine = save(owner, hash('a'), "mine", T0);

        assertThat(tokens.revoke(mine.getId(), other, NOW)).isZero();
        assertThat(tokens.revoke(mine.getId(), owner, NOW)).isEqualTo(1);
        assertThat(tokens.revoke(mine.getId(), owner, NOW.plusSeconds(5))).isZero();

        IngestToken reloaded = tokens.findByIdAndUserId(mine.getId(), owner).orElseThrow();
        assertThat(reloaded.getRevokedAt()).isEqualTo(NOW);
        assertThat(reloaded.isActive()).isFalse();
    }

    @Test
    void lookupFindsAnActiveTokenOfAnEnabledUser() {
        IngestToken saved = save(owner, hash('a'), "mine", T0);

        assertThat(lookup.findActiveByHash(hash('a'))).get().extracting(IngestToken::getId).isEqualTo(saved.getId());
        assertThat(lookup.findActiveByHash(hash('z'))).isEmpty();
    }

    @Test
    void lookupExcludesRevokedTokens() {
        IngestToken saved = save(owner, hash('a'), "mine", T0);
        tokens.revoke(saved.getId(), owner, NOW);

        assertThat(lookup.findActiveByHash(hash('a'))).isEmpty();
    }

    @Test
    void lookupExcludesTokensOfADisabledUser() {
        save(owner, hash('a'), "mine", T0);
        users.updateEnabled(owner, false);
        em.clear();

        assertThat(lookup.findActiveByHash(hash('a'))).isEmpty();
        assertThat(users.findById(owner)).get().extracting(User::isEnabled).isEqualTo(false);
    }

    @Test
    void touchStampsLastUsedAt() {
        IngestToken saved = save(owner, hash('a'), "mine", T0);

        assertThat(lookup.touch(saved.getId(), NOW)).isEqualTo(1);

        assertThat(tokens.findByIdAndUserId(saved.getId(), owner).orElseThrow().getLastUsedAt()).isEqualTo(NOW);
    }

    @Test
    void theUserRowCanBeLockedForUpdate() {
        assertThat(users.findForUpdateById(owner)).isPresent();
        assertThat(users.findForUpdateById(-1L)).isEmpty();
    }
}
