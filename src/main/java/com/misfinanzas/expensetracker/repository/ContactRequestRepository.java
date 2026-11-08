package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.ContactRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * The "Quiero usarla" requests. Not tenant data: they belong to no account and only the admin reads them.
 *
 * <p>A request whose invitation has been used (the person registered) counts as handled: it is derived
 * here, on read, from {@code account_token.used_at}, so registration never has to know about requests.
 */
public interface ContactRequestRepository extends Repository<ContactRequest, Long> {

    ContactRequest save(ContactRequest request);

    Optional<ContactRequest> findById(Long id);

    /** The requests with these ids, in one query (the Activity page resolves names from them). */
    List<ContactRequest> findByIdIn(java.util.Collection<Long> ids);

    /** Every request, newest first, bounded so a flood of requests cannot make the admin page unbounded. */
    List<ContactRequest> findTop200ByOrderByCreatedAtDescIdDesc();

    /** Like {@link #findTop200ByOrderByCreatedAtDescIdDesc} without the ones whose invitation was accepted. */
    @Query("""
            SELECT r FROM ContactRequest r
            WHERE NOT EXISTS (SELECT t FROM AccountToken t WHERE t.id = r.invitationId AND t.usedAt IS NOT NULL)
            ORDER BY r.createdAt DESC, r.id DESC
            """)
    List<ContactRequest> findNotAccepted(Pageable page);

    /** The open requests themselves (see {@link #countOpen}), newest first. */
    @Query("""
            SELECT r FROM ContactRequest r
            WHERE r.handledAt IS NULL
              AND NOT EXISTS (SELECT t FROM AccountToken t WHERE t.id = r.invitationId AND t.usedAt IS NOT NULL)
            ORDER BY r.createdAt DESC, r.id DESC
            """)
    List<ContactRequest> findOpen(Pageable page);

    /** Requests nobody has answered yet: not marked as answered and no accepted invitation. */
    @Query("""
            SELECT COUNT(r) FROM ContactRequest r
            WHERE r.handledAt IS NULL
              AND NOT EXISTS (SELECT t FROM AccountToken t WHERE t.id = r.invitationId AND t.usedAt IS NOT NULL)
            """)
    long countOpen();

    /** Links an invitation to a request that has none yet; 0 when the request is gone or already has one. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE ContactRequest r SET r.invitationId = :invitation WHERE r.id = :id AND r.invitationId IS NULL")
    int linkFirstInvitation(@Param("id") long id, @Param("invitation") long invitation);

    /**
     * Replaces the invitation of a request, only if it still points to {@code previous} (the expired or revoked
     * one the admin saw); 0 when the request is gone or someone linked another invitation meanwhile.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE ContactRequest r SET r.invitationId = :invitation WHERE r.id = :id AND r.invitationId = :previous")
    int replaceInvitation(@Param("id") long id, @Param("previous") long previous, @Param("invitation") long invitation);

    /** Requests received in {@code [from, to)}, answered or not. */
    @Query("SELECT COUNT(r) FROM ContactRequest r WHERE r.createdAt >= :from AND r.createdAt < :to")
    long countCreatedBetween(@Param("from") java.time.Instant from, @Param("to") java.time.Instant to);

    void delete(ContactRequest request);
}
