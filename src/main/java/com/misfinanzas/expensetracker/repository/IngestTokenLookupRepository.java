package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.IngestToken;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * The two ingest-token queries that cannot be scoped to a user because the caller does not know the owner yet: the
 * lookup by the hash of the presented secret, and the last-used stamp that follows it. Deliberately not in
 * RepositoryScopeTest's list.
 */
public interface IngestTokenLookupRepository extends Repository<IngestToken, Long> {

    /** The token with this hash, if it is not revoked and its owner is enabled. */
    @Query("select t from IngestToken t, User u where u.id = t.userId and u.enabled = true"
            + " and t.tokenHash = :hash and t.revokedAt is null")
    Optional<IngestToken> findActiveByHash(@Param("hash") String hash);

    /** Stamps the last use in its own short transaction, so a later rollback does not undo it. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update IngestToken t set t.lastUsedAt = :now where t.id = :id")
    int touch(@Param("id") long id, @Param("now") Instant now);
}
