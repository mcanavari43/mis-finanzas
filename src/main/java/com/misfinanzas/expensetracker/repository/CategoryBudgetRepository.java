package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface CategoryBudgetRepository extends JpaRepository<CategoryBudget, Long> {

    /** Every budget, grouped by currency and then category name. */
    @Query("SELECT b FROM CategoryBudget b ORDER BY b.currency, b.category.displayName")
    List<CategoryBudget> findAllOrdered();

    List<CategoryBudget> findByCurrency(String currency);

    Optional<CategoryBudget> findByCategoryIdAndCurrency(Long categoryId, String currency);
}
