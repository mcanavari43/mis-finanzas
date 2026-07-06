package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Application service for saving, editing, and deleting transactions, and
 * for the dashboard's period aggregation queries.
 *
 * <p>For EXPENSE transactions, the suggested category name is routed
 * through {@link CategoryNormalizer} before persisting, so near-duplicate
 * category names (by normalized key) are silently merged rather than
 * creating a new row (spec: "Silent Near-Duplicate Category Merge").
 * INCOME transactions never carry a category.
 */
public class TransactionService {

    private final TransactionRepository transactionRepository;
    private final CategoryNormalizer categoryNormalizer;

    public TransactionService(TransactionRepository transactionRepository,
                               CategoryNormalizer categoryNormalizer) {
        this.transactionRepository = transactionRepository;
        this.categoryNormalizer = categoryNormalizer;
    }

    public Transaction save(TransactionType type, BigDecimal amount, String currency,
                             LocalDate date, String concept, String categoryName) {
        Category category = resolveCategory(type, categoryName);
        Transaction transaction = new Transaction(type, amount, currency, date, concept, category);
        return transactionRepository.save(transaction);
    }

    public Transaction edit(Long id, BigDecimal amount, String currency, LocalDate date,
                             String concept, String categoryName) {
        Transaction transaction = transactionRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Transaction not found: " + id));
        transaction.setAmount(amount);
        transaction.setCurrency(currency);
        transaction.setDate(date);
        transaction.setConcept(concept);
        transaction.setCategory(resolveCategory(transaction.getType(), categoryName));
        return transactionRepository.save(transaction);
    }

    public void delete(Long id) {
        transactionRepository.deleteById(id);
    }

    public BigDecimal incomeTotal(LocalDate from, LocalDate to) {
        return transactionRepository.sumAmountByTypeAndPeriod(TransactionType.INCOME, from, to);
    }

    public BigDecimal expenseTotal(LocalDate from, LocalDate to) {
        return transactionRepository.sumAmountByTypeAndPeriod(TransactionType.EXPENSE, from, to);
    }

    /**
     * Percentage share of total expenses per category for the period
     * (spec: "Category Percentage Breakdown"). Returns an empty list when
     * there are no expenses in the period, to avoid dividing by zero.
     */
    public List<CategoryBreakdown> categoryBreakdown(LocalDate from, LocalDate to) {
        List<TransactionRepository.CategoryTotal> totals =
                transactionRepository.sumAmountByCategoryAndPeriod(from, to);
        BigDecimal grandTotal = totals.stream()
                .map(TransactionRepository.CategoryTotal::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (grandTotal.compareTo(BigDecimal.ZERO) == 0) {
            return List.of();
        }
        return totals.stream()
                .map(t -> new CategoryBreakdown(t.getCategoryName(), t.getTotal(),
                        t.getTotal().multiply(BigDecimal.valueOf(100))
                                .divide(grandTotal, 2, RoundingMode.HALF_UP)))
                .toList();
    }

    public record CategoryBreakdown(String categoryName, BigDecimal amount, BigDecimal percentage) {
    }

    private Category resolveCategory(TransactionType type, String categoryName) {
        if (type == TransactionType.INCOME) {
            return null;
        }
        return categoryNormalizer.resolve(categoryName);
    }
}
