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

    Category save(Category category);

    Optional<Category> findByIdAndUserId(Long id, Long userId);

    Optional<Category> findByUserIdAndNormalizedKey(Long userId, String normalizedKey);

    List<Category> findByUserIdOrderByDisplayNameAsc(Long userId);

    @Transactional
    @Modifying
    @Query("DELETE FROM Category c WHERE c.userId = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
