package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.IngestToken;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * A user's ingest tokens. Every method is scoped to the owner (RepositoryScopeTest); the lookup by token hash,
 * which cannot be, lives in {@link IngestTokenLookupRepository}.
 */
public interface IngestTokenRepository extends Repository<IngestToken, Long> {

    IngestToken save(IngestToken token);

    /** All of the user's tokens, revoked ones included: active first, then revoked, newest first within each. */
    @Query("select t from IngestToken t where t.userId = :userId"
            + " order by case when t.revokedAt is null then 0 else 1 end, t.createdAt desc, t.id desc")
    List<IngestToken> listByUserId(@Param("userId") Long userId);

    long countByUserIdAndRevokedAtIsNull(Long userId);

    Optional<IngestToken> findByIdAndUserId(Long id, Long userId);

    /** Revokes the user's token if it is still active. Returns 0 when it is unknown, not theirs or already revoked. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update IngestToken t set t.revokedAt = :now where t.id = :id and t.userId = :userId"
            + " and t.revokedAt is null")
    int revoke(@Param("id") long id, @Param("userId") long userId, @Param("now") Instant now);
}
