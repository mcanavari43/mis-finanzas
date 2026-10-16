package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.ContactRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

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

    /** Every request, newest first, bounded so a flood of requests cannot make the admin page unbounded. */
    List<ContactRequest> findTop200ByOrderByCreatedAtDescIdDesc();

    /** Like {@link #findTop200ByOrderByCreatedAtDescIdDesc} without the ones whose invitation was accepted. */
    @Query("""
            SELECT r FROM ContactRequest r
            WHERE NOT EXISTS (SELECT t FROM AccountToken t WHERE t.id = r.invitationId AND t.usedAt IS NOT NULL)
            ORDER BY r.createdAt DESC, r.id DESC
            """)
    List<ContactRequest> findNotAccepted(Pageable page);

    /** Requests nobody has answered yet: not marked as answered and no accepted invitation. */
    @Query("""
            SELECT COUNT(r) FROM ContactRequest r
            WHERE r.handledAt IS NULL
              AND NOT EXISTS (SELECT t FROM AccountToken t WHERE t.id = r.invitationId AND t.usedAt IS NOT NULL)
            """)
    long countOpen();

    void delete(ContactRequest request);
}
