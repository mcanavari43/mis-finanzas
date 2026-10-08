package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Monthly category budgets: one limit per (category, currency). Saving an
 * existing pair updates its limit instead of failing on the unique key.
 */
public class BudgetService {

    private final CategoryBudgetRepository budgetRepository;
    private final CategoryRepository categoryRepository;

    public BudgetService(CategoryBudgetRepository budgetRepository, CategoryRepository categoryRepository) {
        this.budgetRepository = budgetRepository;
        this.categoryRepository = categoryRepository;
    }

    public List<CategoryBudget> findAll() {
        return budgetRepository.findAllOrdered();
    }

    public List<CategoryBudget> findByCurrency(String currency) {
        return budgetRepository.findByCurrency(currency);
    }

    /** Creates the budget, or updates the limit when the pair already exists. */
    public CategoryBudget save(Long categoryId, String currency, BigDecimal monthlyLimit) {
        Category category = categoryRepository.findById(categoryId)
                .orElseThrow(() -> new NoSuchElementException("Category not found: " + categoryId));
        BigDecimal limit = monthlyLimit.setScale(2, RoundingMode.HALF_UP);
        CategoryBudget budget = budgetRepository.findByCategoryIdAndCurrency(categoryId, currency)
                .map(existing -> {
                    existing.setMonthlyLimit(limit);
                    return existing;
                })
                .orElseGet(() -> new CategoryBudget(category, currency, limit));
        return budgetRepository.save(budget);
    }

    public CategoryBudget updateLimit(Long id, BigDecimal monthlyLimit) {
        CategoryBudget budget = budgetRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Budget not found: " + id));
        budget.setMonthlyLimit(monthlyLimit.setScale(2, RoundingMode.HALF_UP));
        return budgetRepository.save(budget);
    }

    public void delete(Long id) {
        CategoryBudget budget = budgetRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Budget not found: " + id));
        budgetRepository.delete(budget);
    }
}
