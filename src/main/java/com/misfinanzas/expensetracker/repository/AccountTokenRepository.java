package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Account tokens, looked up by the hash of the raw token (never the raw
 * token). Redemption is one conditional UPDATE: it changes exactly one row for
 * the single winner and zero rows for everyone else, so concurrent redeemers
 * cannot both succeed.
 */
public interface AccountTokenRepository extends Repository<AccountToken, Long> {

    AccountToken save(AccountToken token);

    Optional<AccountToken> findByTokenHash(String tokenHash);

    /** Read-only twin of {@link #redeem}'s conditions; does not consume the token. */
    @Query("select count(t) > 0 from AccountToken t where t.tokenHash = :hash and t.purpose = :purpose"
            + " and t.usedAt is null and t.revokedAt is null and t.expiresAt > :now")
    boolean isRedeemable(@Param("hash") String hash, @Param("purpose") TokenPurpose purpose,
                         @Param("now") Instant now);

    /** Marks the token used if, and only if, it is still unused, unrevoked and unexpired. Returns 1 or 0. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AccountToken t set t.usedAt = :now where t.tokenHash = :hash and t.purpose = :purpose"
            + " and t.usedAt is null and t.revokedAt is null and t.expiresAt > :now")
    int redeem(@Param("hash") String hash, @Param("purpose") TokenPurpose purpose, @Param("now") Instant now);

    /** Revokes a pending invitation. Returns 0 when it is unknown, used, revoked or not an invitation. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AccountToken t set t.revokedAt = :now where t.id = :id and t.purpose = "
            + "com.misfinanzas.expensetracker.domain.TokenPurpose.INVITATION"
            + " and t.usedAt is null and t.revokedAt is null")
    int revokeInvitation(@Param("id") long id, @Param("now") Instant now);
}
