package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Budgets of one user. Extends the bare {@link Repository}: every method but
 * {@link #save} and {@link #delete} takes a {@code userId}; the entity given to
 * {@code delete} was loaded with {@link #findByIdAndUserId}
 * (see {@code RepositoryScopeTest}).
 */
public interface CategoryBudgetRepository extends Repository<CategoryBudget, Long> {

    /**
     * Inserts or updates. This method has no userId: the entity must have been
     * created with its owner or loaded through {@link #findByIdAndUserId} before it is saved.
     */
    CategoryBudget save(CategoryBudget budget);

    /**
     * Deletes the given entity. This method has no userId: only pass an entity
     * that was loaded through {@link #findByIdAndUserId}, never one built from
     * a request id.
     */
    void delete(CategoryBudget budget);

    Optional<CategoryBudget> findByIdAndUserId(Long id, Long userId);

    /** The user's budgets, grouped by currency and then category name. */
    @Query("SELECT b FROM CategoryBudget b WHERE b.userId = :userId ORDER BY b.currency, b.category.displayName")
    List<CategoryBudget> findAllOrdered(@Param("userId") Long userId);

    List<CategoryBudget> findByUserIdAndCurrency(Long userId, String currency);

    Optional<CategoryBudget> findByUserIdAndCategoryIdAndCurrency(Long userId, Long categoryId, String currency);

    /** The user's budgets of one category, one per currency. */
    List<CategoryBudget> findByUserIdAndCategoryId(Long userId, Long categoryId);

    @Transactional
    @Modifying
    @Query("DELETE FROM CategoryBudget b WHERE b.userId = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
