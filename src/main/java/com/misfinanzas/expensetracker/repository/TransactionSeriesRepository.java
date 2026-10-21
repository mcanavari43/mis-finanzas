package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.TransactionSeries;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Transaction series of one user. Like {@link TransactionRepository} it extends the bare {@link Repository}, so
 * nothing can be read or deleted without naming the owner (see {@code RepositoryScopeTest}).
 */
public interface TransactionSeriesRepository extends Repository<TransactionSeries, Long> {

    /** Inserts a series created with its owner (series are never updated). */
    TransactionSeries save(TransactionSeries series);

    Optional<TransactionSeries> findByIdAndUserId(Long id, Long userId);

    /**
     * The user's series, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. Deleting
     * installments takes this lock first, so two concurrent deletes of the same series run one after the other
     * and the second one sees whether the first left the series empty.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TransactionSeries> findForUpdateByIdAndUserId(Long id, Long userId);

    /**
     * Deletes the user's series only if no transaction belongs to it any more, in one statement (no
     * count-then-delete). Returns 1 when it was deleted, 0 when installments remain or the series is not the
     * user's.
     */
    @Transactional
    @Modifying
    @Query("""
            DELETE FROM TransactionSeries s
            WHERE s.id = :id AND s.userId = :userId
              AND NOT EXISTS (SELECT 1 FROM Transaction t WHERE t.series.id = s.id)
            """)
    int deleteEmptyByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);
}
