package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Categories of one user. Extends the bare {@link Repository}: every method but
 * {@link #save} takes a {@code userId} (see {@code RepositoryScopeTest}).
 */
public interface CategoryRepository extends Repository<Category, Long> {

    /**
     * Inserts or updates. This method has no userId: the entity must have been
     * created with its owner or loaded through a userId-scoped lookup
     * ({@link #findByIdAndUserId}, {@link #findByUserIdAndNormalizedKey}) before it is saved.
     */
    Category save(Category category);

    Optional<Category> findByIdAndUserId(Long id, Long userId);

    Optional<Category> findByUserIdAndNormalizedKey(Long userId, String normalizedKey);

    List<Category> findByUserIdOrderByDisplayNameAsc(Long userId);

    long countByUserId(Long userId);

    /** How many of the user's categories use each colour slot (unused slots are absent). */
    @Query("SELECT c.colorSlot AS slot, COUNT(c) AS count FROM Category c WHERE c.userId = :userId GROUP BY c.colorSlot")
    List<SlotUsage> countColorSlots(@Param("userId") Long userId);

    interface SlotUsage {
        Integer getSlot();

        Long getCount();
    }

    /**
     * Deletes the user's category; returns 0 when the id is unknown or belongs to someone else. Pending changes
     * (moved transactions and budgets) are flushed first so the composite foreign keys see them.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM Category c WHERE c.id = :id AND c.userId = :userId")
    int deleteByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

    @Transactional
    @Modifying
    @Query("DELETE FROM Category c WHERE c.userId = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
