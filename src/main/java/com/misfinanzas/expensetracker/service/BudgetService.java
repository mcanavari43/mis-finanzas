package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Monthly category budgets: one limit per (user, category, currency). Saving an
 * existing pair updates its limit instead of failing on the unique key. A
 * category or budget id that is not the user's is a {@link NoSuchElementException}.
 */
public class BudgetService {

    private final CategoryBudgetRepository budgetRepository;
    private final CategoryRepository categoryRepository;

    public BudgetService(CategoryBudgetRepository budgetRepository, CategoryRepository categoryRepository) {
        this.budgetRepository = budgetRepository;
        this.categoryRepository = categoryRepository;
    }

    public List<CategoryBudget> findAll(long userId) {
        return budgetRepository.findAllOrdered(userId);
    }

    public List<CategoryBudget> findByCurrency(long userId, String currency) {
        return budgetRepository.findByUserIdAndCurrency(userId, currency);
    }

    /** The user's categories, alphabetical: the choices for a new budget. */
    public List<Category> categories(long userId) {
        return categoryRepository.findByUserIdOrderByDisplayNameAsc(userId);
    }

    /** Creates the budget, or updates the limit when the pair already exists. */
    public CategoryBudget save(long userId, Long categoryId, String currency, BigDecimal monthlyLimit) {
        Category category = categoryRepository.findByIdAndUserId(categoryId, userId)
                .orElseThrow(() -> new NoSuchElementException("Category not found: " + categoryId));
        BigDecimal limit = monthlyLimit.setScale(2, RoundingMode.HALF_UP);
        CategoryBudget budget = budgetRepository.findByUserIdAndCategoryIdAndCurrency(userId, categoryId, currency)
                .map(existing -> {
                    existing.setMonthlyLimit(limit);
                    return existing;
                })
                .orElseGet(() -> new CategoryBudget(userId, category, currency, limit));
        return budgetRepository.save(budget);
    }

    /**
     * Sets the monthly limit of each given category in one currency, as the Customize page submits them: a
     * {@code null} limit means no budget (an existing one is removed), any other limit is saved like
     * {@link #save}. Every id is checked to be the user's before anything is written, so a foreign or missing
     * id changes nothing. Categories not in the map keep their budgets.
     */
    @Transactional
    public void saveMonthlyLimits(long userId, String currency, Map<Long, BigDecimal> limits) {
        Set<Long> owned = categoryRepository.findByUserIdOrderByDisplayNameAsc(userId).stream()
                .map(Category::getId)
                .collect(Collectors.toSet());
        limits.keySet().stream().filter(id -> !owned.contains(id)).findFirst().ifPresent(id -> {
            throw new NoSuchElementException("Category not found: " + id);
        });
        limits.forEach((categoryId, limit) -> {
            if (limit == null) {
                budgetRepository.findByUserIdAndCategoryIdAndCurrency(userId, categoryId, currency)
                        .ifPresent(budgetRepository::delete);
            } else {
                save(userId, categoryId, currency, limit);
            }
        });
    }

    public CategoryBudget updateLimit(long userId, Long id, BigDecimal monthlyLimit) {
        CategoryBudget budget = budgetRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new NoSuchElementException("Budget not found: " + id));
        budget.setMonthlyLimit(monthlyLimit.setScale(2, RoundingMode.HALF_UP));
        return budgetRepository.save(budget);
    }

    public void delete(long userId, Long id) {
        CategoryBudget budget = budgetRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new NoSuchElementException("Budget not found: " + id));
        budgetRepository.delete(budget);
    }
}
