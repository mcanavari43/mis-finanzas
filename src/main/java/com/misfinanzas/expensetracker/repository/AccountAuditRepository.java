package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;

/** The append-only audit trail of admin account actions. There is deliberately no update or delete. */
public interface AccountAuditRepository extends Repository<AccountAudit, Long> {

    AccountAudit save(AccountAudit entry);

    /** The latest entries for the admin Activity list, newest first. */
    List<AccountAudit> findTop50ByOrderByCreatedAtDescIdDesc();

    /** Entries where the account is the actor or the target, newest first; the page bounds the count. */
    @Query("""
            SELECT a FROM AccountAudit a
            WHERE a.actorUserId = :userId OR a.targetUserId = :userId
            ORDER BY a.createdAt DESC, a.id DESC
            """)
    List<AccountAudit> searchByUserId(@Param("userId") long userId, Pageable page);

    /**
     * Entries whose actor or target email matches a lowercase LIKE pattern, newest first. The pattern uses
     * {@code !} as its escape character, so the caller can match {@code %} and {@code _} literally.
     */
    @Query("""
            SELECT a FROM AccountAudit a
            WHERE EXISTS (SELECT 1 FROM User u WHERE u.id = a.actorUserId AND LOWER(u.email) LIKE :pattern ESCAPE '!')
               OR EXISTS (SELECT 1 FROM User u WHERE u.id = a.targetUserId AND LOWER(u.email) LIKE :pattern ESCAPE '!')
            ORDER BY a.createdAt DESC, a.id DESC
            """)
    List<AccountAudit> searchByEmail(@Param("pattern") String pattern, Pageable page);
}
