package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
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

    /** The tokens with these ids (for example the invitations linked to contact requests). */
    List<AccountToken> findByIdIn(Collection<Long> ids);

    /** The latest 200 tokens of one purpose in any state, newest first. */
    List<AccountToken> findTop200ByPurposeOrderByCreatedAtDescIdDesc(TokenPurpose purpose);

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

    /** Tokens of the purpose that could still be redeemed at {@code now}, newest first (for the admin lists). */
    @Query("select t from AccountToken t where t.purpose = :purpose and t.usedAt is null and t.revokedAt is null"
            + " and t.expiresAt > :now order by t.createdAt desc, t.id desc")
    List<AccountToken> findPending(@Param("purpose") TokenPurpose purpose, @Param("now") Instant now);

    /** Revokes every pending password-reset link of one user. Returns how many were revoked. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AccountToken t set t.revokedAt = :now where t.userId = :userId and t.purpose = "
            + "com.misfinanzas.expensetracker.domain.TokenPurpose.PASSWORD_RESET"
            + " and t.usedAt is null and t.revokedAt is null")
    int revokePendingResets(@Param("userId") long userId, @Param("now") Instant now);

    /** Revokes one pending password-reset link. Returns 0 when it is unknown, used, revoked or not a reset. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AccountToken t set t.revokedAt = :now where t.id = :id and t.purpose = "
            + "com.misfinanzas.expensetracker.domain.TokenPurpose.PASSWORD_RESET"
            + " and t.usedAt is null and t.revokedAt is null")
    int revokePasswordReset(@Param("id") long id, @Param("now") Instant now);

    /** Revokes every pending email-verification link of one user. Returns how many were revoked. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AccountToken t set t.revokedAt = :now where t.userId = :userId and t.purpose = "
            + "com.misfinanzas.expensetracker.domain.TokenPurpose.EMAIL_VERIFICATION"
            + " and t.usedAt is null and t.revokedAt is null")
    int revokePendingVerifications(@Param("userId") long userId, @Param("now") Instant now);

    /** Tokens of the purpose issued for one user at or after {@code since}, in any state (for rate limits). */
    @Query("select count(t) from AccountToken t where t.userId = :userId and t.purpose = :purpose"
            + " and t.createdAt >= :since")
    long countIssuedSince(@Param("userId") long userId, @Param("purpose") TokenPurpose purpose,
                          @Param("since") Instant since);

    // ---- admin overview ----

    /** How many tokens of the purpose could still be redeemed at {@code now}. */
    @Query("select count(t) from AccountToken t where t.purpose = :purpose and t.usedAt is null"
            + " and t.revokedAt is null and t.expiresAt > :now")
    long countPending(@Param("purpose") TokenPurpose purpose, @Param("now") Instant now);

    /** Tokens of the purpose created in {@code [from, to)}, in any state. */
    @Query("select count(t) from AccountToken t where t.purpose = :purpose and t.createdAt >= :from"
            + " and t.createdAt < :to")
    long countCreatedBetween(@Param("purpose") TokenPurpose purpose, @Param("from") Instant from,
                             @Param("to") Instant to);

    /** Tokens of the purpose created in {@code [from, to)} that were used. */
    @Query("select count(t) from AccountToken t where t.purpose = :purpose and t.createdAt >= :from"
            + " and t.createdAt < :to and t.usedAt is not null")
    long countUsedCreatedBetween(@Param("purpose") TokenPurpose purpose, @Param("from") Instant from,
                                 @Param("to") Instant to);

    /** Tokens created in {@code [from, to)} that are settled at {@code now}: used, revoked or expired. */
    @Query("select count(t) from AccountToken t where t.purpose = :purpose and t.createdAt >= :from"
            + " and t.createdAt < :to and (t.usedAt is not null or t.revokedAt is not null or t.expiresAt <= :now)")
    long countResolvedCreatedBetween(@Param("purpose") TokenPurpose purpose, @Param("from") Instant from,
                                     @Param("to") Instant to, @Param("now") Instant now);

    /** Pending tokens of the purpose that expire in {@code (now, until]}, soonest first. */
    @Query("select t from AccountToken t where t.purpose = :purpose and t.usedAt is null and t.revokedAt is null"
            + " and t.expiresAt > :now and t.expiresAt <= :until order by t.expiresAt asc, t.id asc")
    List<AccountToken> findPendingExpiring(@Param("purpose") TokenPurpose purpose, @Param("now") Instant now,
                                           @Param("until") Instant until);
}
