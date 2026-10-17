package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Monthly category budgets, versioned by month: a limit is saved "from a month on" and applies until the next
 * version of the same (user, category, currency), so changing November never touches October or any earlier
 * month. A version without a limit is a tombstone: no budget from its month on. A category id that is not the
 * user's is a {@link NoSuchElementException}.
 */
public class BudgetService {

    private final CategoryBudgetRepository budgetRepository;
    private final CategoryRepository categoryRepository;

    private final TransactionTemplate transaction;

    public BudgetService(CategoryBudgetRepository budgetRepository, CategoryRepository categoryRepository,
                         PlatformTransactionManager transactionManager) {
        this.budgetRepository = budgetRepository;
        this.categoryRepository = categoryRepository;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** Every version of the user's budgets, in every currency. */
    public List<CategoryBudget> findAll(long userId) {
        return budgetRepository.findAllOrdered(userId);
    }

    /** The limits in force in {@code month}, by category id; categories with no budget that month are absent. */
    public Map<Long, BigDecimal> limitsInForce(long userId, String currency, YearMonth month) {
        Map<Long, BigDecimal> limits = new HashMap<>();
        BudgetVersions.inForce(budgetRepository.findInForce(userId, currency, month.atDay(1)))
                .forEach((categoryId, version) -> {
                    if (!version.isTombstone()) {
                        limits.put(categoryId, version.getMonthlyLimit());
                    }
                });
        return limits;
    }

    /** The user's categories, alphabetical: the choices for a new budget. */
    public List<Category> categories(long userId) {
        return categoryRepository.findByUserIdOrderByDisplayNameAsc(userId);
    }

    /**
     * Sets the limit of one category from {@code month} on (see {@link #saveMonthlyLimits}).
     */
    public void save(long userId, Long categoryId, String currency, YearMonth month, BigDecimal monthlyLimit) {
        saveMonthlyLimits(userId, currency, month, Collections.singletonMap(categoryId, monthlyLimit));
    }

    /**
     * Sets the limit of each given category in one currency from {@code month} on, as the Customize page
     * submits them. Only the version that starts in {@code month} is created or updated: earlier months keep
     * their limit and later versions stay. A {@code null} limit means no budget from that month, written as a
     * tombstone. Nothing is written when the limit equals the one already in force in the month (a blank where
     * there is no budget either, included), so saving an untouched form leaves no rows behind. Every id is
     * checked to be the user's before anything is written, so a foreign or missing id changes nothing.
     * Categories not in the map keep their budgets.
     *
     * <p>Two saves racing on the same (category, currency, month) can both decide to insert, and the loser hits
     * the unique key. The whole save then runs once more in a new transaction, which finds the winner's row and
     * updates it in place, so the later save wins instead of the user seeing an error.
     */
    public void saveMonthlyLimits(long userId, String currency, YearMonth month, Map<Long, BigDecimal> limits) {
        try {
            transaction.executeWithoutResult(status -> write(userId, currency, month, limits));
        } catch (DataIntegrityViolationException raced) {
            transaction.executeWithoutResult(status -> write(userId, currency, month, limits));
        }
    }

    private void write(long userId, String currency, YearMonth month, Map<Long, BigDecimal> limits) {
        Map<Long, Category> owned = categoryRepository.findByUserIdOrderByDisplayNameAsc(userId).stream()
                .collect(Collectors.toMap(Category::getId, Function.identity()));
        limits.keySet().stream().filter(id -> !owned.containsKey(id)).findFirst().ifPresent(id -> {
            throw new NoSuchElementException("Category not found: " + id);
        });
        LocalDate from = month.atDay(1);
        Map<Long, CategoryBudget> inForce = BudgetVersions.inForce(budgetRepository.findInForce(userId, currency, from));
        limits.forEach((categoryId, typed) -> {
            BigDecimal limit = typed == null ? null : typed.setScale(2, RoundingMode.HALF_UP);
            CategoryBudget current = inForce.get(categoryId);
            BigDecimal currentLimit = current == null ? null : current.getMonthlyLimit();
            boolean unchanged = limit == null ? currentLimit == null
                    : currentLimit != null && currentLimit.compareTo(limit) == 0;
            if (unchanged) {
                return;
            }
            CategoryBudget version = budgetRepository
                    .findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(userId, categoryId, currency, from)
                    .orElseGet(() -> new CategoryBudget(userId, owned.get(categoryId), currency, from, null));
            version.setMonthlyLimit(limit);
            budgetRepository.save(version);
        });
    }
}
