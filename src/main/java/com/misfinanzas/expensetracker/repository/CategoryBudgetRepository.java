package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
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

    /** Every version of the user's budgets, grouped by currency, category name and then month. */
    @Query("SELECT b FROM CategoryBudget b WHERE b.userId = :userId"
            + " ORDER BY b.currency, b.category.displayName, b.effectiveFrom")
    List<CategoryBudget> findAllOrdered(@Param("userId") Long userId);

    /**
     * The versions of one currency that started on or before {@code month} (the first day of a month), oldest
     * first. The latest version of each category is the one in force in that month.
     */
    @Query("SELECT b FROM CategoryBudget b WHERE b.userId = :userId AND b.currency = :currency"
            + " AND b.effectiveFrom <= :month ORDER BY b.effectiveFrom")
    List<CategoryBudget> findInForce(@Param("userId") Long userId, @Param("currency") String currency,
                                     @Param("month") LocalDate month);

    /** The versions of every currency that started on or before {@code month}, oldest first. */
    @Query("SELECT b FROM CategoryBudget b WHERE b.userId = :userId AND b.effectiveFrom <= :month"
            + " ORDER BY b.effectiveFrom")
    List<CategoryBudget> findStartedBy(@Param("userId") Long userId, @Param("month") LocalDate month);

    /** Removes the "no budget" versions of one category in one currency (used when merging categories). */
    @Transactional
    @Modifying
    @Query("DELETE FROM CategoryBudget b WHERE b.userId = :userId AND b.category.id = :categoryId"
            + " AND b.currency = :currency AND b.monthlyLimit IS NULL")
    int deleteTombstones(@Param("userId") Long userId, @Param("categoryId") Long categoryId,
                         @Param("currency") String currency);

    /** The version of one category and currency that starts exactly in {@code effectiveFrom}, if any. */
    Optional<CategoryBudget> findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(Long userId, Long categoryId,
                                                                                String currency,
                                                                                LocalDate effectiveFrom);

    /** Every version of the user's budgets of one category, in every currency. */
    List<CategoryBudget> findByUserIdAndCategoryId(Long userId, Long categoryId);

    @Transactional
    @Modifying
    @Query("DELETE FROM CategoryBudget b WHERE b.userId = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
