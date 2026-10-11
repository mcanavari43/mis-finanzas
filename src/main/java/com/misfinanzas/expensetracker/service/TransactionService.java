package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Application service for saving, editing, and deleting transactions, and
 * for the dashboard's period aggregation queries.
 *
 * <p>Every method takes the owner's {@code userId} first and only ever sees
 * that user's rows; an id that does not exist for the user is a
 * {@link NoSuchElementException} (404), whoever it belongs to.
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

    public Transaction save(long userId, TransactionType type, TransactionCommand command) {
        Category category = resolveCategory(userId, type, command);
        Transaction transaction = new Transaction(userId, type, command.amount(), command.currency(),
                command.date(), command.concept(), category);
        return transactionRepository.save(transaction);
    }

    public Transaction edit(long userId, Long id, TransactionCommand command) {
        // Looked up first: an id that is not the user's must not create a category on the way to its 404.
        Transaction transaction = find(userId, id);
        transaction.setAmount(command.amount());
        transaction.setCurrency(command.currency());
        transaction.setDate(command.date());
        transaction.setConcept(command.concept());
        transaction.setCategory(resolveCategory(userId, transaction.getType(), command));
        return transactionRepository.save(transaction);
    }

    /** The user's transaction; an unknown id and another user's id are indistinguishable (both 404). */
    public Transaction find(long userId, Long id) {
        return transactionRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new NoSuchElementException("Transaction not found: " + id));
    }

    public void delete(long userId, Long id) {
        if (transactionRepository.deleteByIdAndUserId(id, userId) == 0) {
            throw new NoSuchElementException("Transaction not found: " + id);
        }
    }

    /** The user's categories, alphabetical: the choices of the expense form. */
    public List<Category> categories(long userId) {
        return categoryNormalizer.categories(userId);
    }

    /** The user's category matching {@code name} by normalized key, if any (never creates one). */
    public Optional<Category> existingCategory(long userId, String name) {
        return categoryNormalizer.existing(userId, name);
    }

    /** The user's category names, for the receipt extraction prompt. */
    public List<String> categoryNames(long userId) {
        return categoryNormalizer.names(userId);
    }

    /** Ledger rows within a date range, newest first (filtered and sorted by the database). */
    public List<Transaction> transactionsInPeriod(long userId, LocalDate from, LocalDate to) {
        return transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(userId, from, to);
    }

    /**
     * Income, expense and row count per currency for a date range, one entry
     * per currency present (never mixed), most used first and ties broken
     * alphabetically, like the dashboard's currency selector.
     */
    public List<CurrencySummary> ledgerSummary(long userId, LocalDate from, LocalDate to) {
        Map<String, CurrencySummary> byCurrency = new LinkedHashMap<>();
        List<TransactionRepository.CurrencyTypeTotal> rows =
                transactionRepository.sumByCurrencyAndTypeInPeriod(userId, from, to);
        for (TransactionRepository.CurrencyTypeTotal row : rows) {
            CurrencySummary current = byCurrency.getOrDefault(row.getCurrency(),
                    new CurrencySummary(row.getCurrency(), BigDecimal.ZERO, BigDecimal.ZERO, 0));
            BigDecimal total = row.getTotal() != null ? row.getTotal() : BigDecimal.ZERO;
            long count = row.getCount() != null ? row.getCount() : 0;
            byCurrency.put(row.getCurrency(), row.getType() == TransactionType.INCOME
                    ? new CurrencySummary(current.currency(), current.income().add(total), current.expense(),
                    current.count() + count)
                    : new CurrencySummary(current.currency(), current.income(), current.expense().add(total),
                    current.count() + count));
        }
        return byCurrency.values().stream()
                .sorted(Comparator.comparingLong(CurrencySummary::count).reversed()
                        .thenComparing(CurrencySummary::currency))
                .toList();
    }

    public BigDecimal incomeTotal(long userId, LocalDate from, LocalDate to, String currency) {
        return transactionRepository.sumAmountByTypeAndPeriod(userId, TransactionType.INCOME, currency, from, to);
    }

    public BigDecimal expenseTotal(long userId, LocalDate from, LocalDate to, String currency) {
        return transactionRepository.sumAmountByTypeAndPeriod(userId, TransactionType.EXPENSE, currency, from, to);
    }

    /**
     * Currencies present in the period, most used first. The dashboard
     * aggregates one currency at a time and offers these as the choices.
     */
    public List<String> currenciesInPeriod(long userId, LocalDate from, LocalDate to) {
        return transactionRepository.findCurrenciesByPeriod(userId, from, to);
    }

    /**
     * Percentage share of total expenses per category for the period, in a
     * single currency (spec: "Category Percentage Breakdown"). Returns an
     * empty list when there are no expenses in the period, to avoid dividing
     * by zero.
     */
    public List<CategoryBreakdown> categoryBreakdown(long userId, LocalDate from, LocalDate to,
                                                     String currency) {
        List<TransactionRepository.CategoryTotal> totals =
                transactionRepository.sumAmountByCategoryAndPeriod(userId, currency, from, to);
        BigDecimal grandTotal = totals.stream()
                .map(TransactionRepository.CategoryTotal::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (grandTotal.compareTo(BigDecimal.ZERO) == 0) {
            return List.of();
        }
        return distributePercentages(totals, grandTotal);
    }

    /**
     * Splits 100% across {@code totals} using the largest-remainder method
     * (Hare-Niemeyer): each row's exact percentage is floored to 2 decimals,
     * then the leftover hundredths are handed out one cent at a time to the
     * rows with the largest fractional remainder, so the rounded values
     * always sum to exactly 100.00 regardless of how the amounts divide.
     * Ties in remainder are broken by original row order.
     */
    private List<CategoryBreakdown> distributePercentages(
            List<TransactionRepository.CategoryTotal> totals, BigDecimal grandTotal) {
        int rowCount = totals.size();
        BigDecimal[] flooredPercentages = new BigDecimal[rowCount];
        BigDecimal[] remainders = new BigDecimal[rowCount];
        BigDecimal flooredSum = BigDecimal.ZERO;
        for (int i = 0; i < rowCount; i++) {
            BigDecimal exactPercentage = totals.get(i).getTotal()
                    .multiply(BigDecimal.valueOf(100))
                    .divide(grandTotal, 10, RoundingMode.HALF_UP);
            BigDecimal floored = exactPercentage.setScale(2, RoundingMode.FLOOR);
            flooredPercentages[i] = floored;
            remainders[i] = exactPercentage.subtract(floored);
            flooredSum = flooredSum.add(floored);
        }
        int shortfallCents = BigDecimal.valueOf(100).subtract(flooredSum)
                .movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP)
                .intValueExact();

        Integer[] rowsByRemainderDesc = IntStream.range(0, rowCount).boxed().toArray(Integer[]::new);
        Arrays.sort(rowsByRemainderDesc, Comparator
                .<Integer, BigDecimal>comparing(i -> remainders[i]).reversed()
                .thenComparing(Comparator.naturalOrder()));

        BigDecimal centAdjustment = new BigDecimal("0.01");
        for (int rank = 0; rank < shortfallCents; rank++) {
            int row = rowsByRemainderDesc[rank];
            flooredPercentages[row] = flooredPercentages[row].add(centAdjustment);
        }

        List<CategoryBreakdown> breakdown = new ArrayList<>(rowCount);
        for (int i = 0; i < rowCount; i++) {
            Integer slot = totals.get(i).getColorSlot();
            breakdown.add(new CategoryBreakdown(totals.get(i).getCategoryName(), totals.get(i).getTotal(),
                    flooredPercentages[i], slot != null ? slot : 1));
        }
        return breakdown;
    }

    /**
     * One category's share; {@code colorSlot} is the category's own colour (see {@link CategoryColors}).
     * {@code other} marks the "Others" slice of a {@link CategoryChart}, which has no category nor slot.
     */
    public record CategoryBreakdown(String categoryName, BigDecimal amount, BigDecimal percentage, int colorSlot,
                                    boolean other) {

        public CategoryBreakdown(String categoryName, BigDecimal amount, BigDecimal percentage, int colorSlot) {
            this(categoryName, amount, percentage, colorSlot, false);
        }
    }

    /** One currency's figures for the ledger summary strip. */
    public record CurrencySummary(String currency, BigDecimal income, BigDecimal expense, long count) {
    }

    /**
     * An expense's category: a new name (resolved through the normalizer, so near-duplicates merge) wins over
     * a selected id, which must be one of the user's categories (another user's id is a 404, like a missing one).
     */
    private Category resolveCategory(long userId, TransactionType type, TransactionCommand command) {
        if (type == TransactionType.INCOME) {
            return null;
        }
        String newName = command.newCategoryName();
        if (newName != null && !newName.isBlank()) {
            return categoryNormalizer.resolve(userId, newName);
        }
        if (command.categoryId() == null) {
            throw new IllegalArgumentException("category is required for an expense");
        }
        return categoryNormalizer.find(userId, command.categoryId());
    }
}
