package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSeries;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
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
 *
 * <p>An expense paid in installments is stored as a {@link TransactionSeries}
 * plus one ordinary EXPENSE per installment (see {@link InstallmentPlan}),
 * all written in one database transaction. Deleting an installment takes a
 * {@link DeleteScope}; a series left without installments is deleted with
 * its last one.
 */
public class TransactionService {

    private final TransactionRepository transactionRepository;
    private final CategoryNormalizer categoryNormalizer;
    private final TransactionSeriesRepository seriesRepository;
    private final TransactionTemplate transaction;

    public TransactionService(TransactionRepository transactionRepository,
                               CategoryNormalizer categoryNormalizer,
                               TransactionSeriesRepository seriesRepository,
                               PlatformTransactionManager transactionManager) {
        this.transactionRepository = transactionRepository;
        this.categoryNormalizer = categoryNormalizer;
        this.seriesRepository = seriesRepository;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** Whether the user already has any transaction (the first one fires an analytics event). */
    public boolean hasTransactions(long userId) {
        return transactionRepository.existsByUserId(userId);
    }

    public Transaction save(long userId, TransactionType type, TransactionCommand command) {
        Category category = resolveCategory(userId, type, command);
        Transaction transaction = new Transaction(userId, type, command.amount(), command.currency(),
                command.date(), command.concept(), category);
        return transactionRepository.save(transaction);
    }

    /**
     * An expense posted by the ingest endpoint: flagged for review, stamped with the idempotency key and the
     * normalized merchant it is deduplicated on, and created at {@code createdAt} (the injected clock's instant,
     * which the duplicate window compares against). The category is resolved like any other expense's.
     */
    public Transaction saveIngested(long userId, TransactionCommand command, String ingestKey, String merchantKey,
                                    Instant createdAt) {
        Category category = resolveCategory(userId, TransactionType.EXPENSE, command);
        return transactionRepository.save(Transaction.ingested(userId, command.amount(), command.currency(),
                command.date(), command.concept(), category, ingestKey, merchantKey, createdAt));
    }

    /**
     * A total of {@code command.amount()} split into {@code count} monthly installments: an expense paid, or an
     * income collected, in installments. One series and {@code count} transactions of {@code type} with the
     * command's concept, currency and category (none for an income), created atomically. The first installment
     * falls on {@code command.date()}, or in {@code startMonth} when given.
     *
     * @return the installments in order
     * @throws IllegalArgumentException when the plan is invalid (see {@link InstallmentPlan#of}) or an expense's
     *                                  category is missing; nothing is written then
     */
    public List<Transaction> saveInstallments(long userId, TransactionType type, TransactionCommand command,
                                              int count, YearMonth startMonth) {
        InstallmentPlan plan = InstallmentPlan.of(command.amount(), count, command.date(), startMonth);
        // Resolved before the transaction, exactly like for a single transaction.
        Category category = resolveCategory(userId, type, command);
        return transaction.execute(status -> {
            TransactionSeries series = seriesRepository.save(
                    TransactionSeries.installments(userId, plan.total(), plan.count(), plan.startDate()));
            List<Transaction> saved = new ArrayList<>(plan.count());
            for (InstallmentPlan.Installment installment : plan.installments()) {
                saved.add(transactionRepository.save(new Transaction(userId, type,
                        installment.amount(), command.currency(), installment.date(), command.concept(), category,
                        series, installment.number())));
            }
            return saved;
        });
    }

    /**
     * Edits one transaction. For an installment only that row changes: its series, position and the other
     * installments stay as they are.
     */
    public Transaction edit(long userId, Long id, TransactionCommand command) {
        // Looked up first: an id that is not the user's must not create a category on the way to its 404.
        Transaction transaction = find(userId, id);
        transaction.setAmount(command.amount());
        transaction.setCurrency(command.currency());
        transaction.setDate(command.date());
        transaction.setConcept(command.concept());
        transaction.setCategory(resolveCategory(userId, transaction.getType(), command));
        // Editing is a review: the user has looked at the row and corrected what was wrong (spec R21).
        transaction.markReviewed();
        return transactionRepository.save(transaction);
    }

    /** Clears the review flag of the user's transaction; idempotent, and a 404 for an id that is not theirs. */
    public void markReviewed(long userId, Long id) {
        Transaction transaction = find(userId, id);
        transaction.markReviewed();
        transactionRepository.save(transaction);
    }

    /** The user's ingested expenses still to review within a date range, newest first. */
    public List<Transaction> transactionsNeedingReview(long userId, LocalDate from, LocalDate to) {
        return transactionRepository.findNeedingReview(userId, from, to);
    }

    /** How many of the user's rows within a date range still need a review. */
    public long reviewCount(long userId, LocalDate from, LocalDate to) {
        return transactionRepository.countNeedingReview(userId, from, to);
    }

    /** The user's transaction; an unknown id and another user's id are indistinguishable (both 404). */
    public Transaction find(long userId, Long id) {
        return transactionRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new NoSuchElementException("Transaction not found: " + id));
    }

    /** Deletes only this transaction (for an installment, only that one). */
    public void delete(long userId, Long id) {
        delete(userId, id, DeleteScope.ONLY_THIS);
    }

    /**
     * Deletes the user's transaction, or for an installment with {@link DeleteScope#THIS_AND_FOLLOWING} it and
     * every later installment of the series. When no installment of the series remains, the series goes too.
     * Looked up through the owner first, so another user's id is a 404 and nothing is deleted.
     *
     * <p>For an installment the series row is locked first, so concurrent deletes in the same series serialize;
     * the empty-series cleanup is then a single conditional delete ({@code NOT EXISTS}), never count-then-delete.
     */
    public void delete(long userId, Long id, DeleteScope scope) {
        transaction.executeWithoutResult(status -> {
            Transaction target = find(userId, id);
            TransactionSeries series = target.getSeries();
            if (series != null) {
                seriesRepository.findForUpdateByIdAndUserId(series.getId(), userId);
            }
            if (series != null && scope == DeleteScope.THIS_AND_FOLLOWING) {
                transactionRepository.deleteSeriesFrom(userId, series.getId(), target.getInstallmentNumber());
            } else if (transactionRepository.deleteByIdAndUserId(id, userId) == 0) {
                throw new NoSuchElementException("Transaction not found: " + id);
            }
            if (series != null) {
                seriesRepository.deleteEmptyByIdAndUserId(series.getId(), userId);
            }
        });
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
        return spending(userId, from, to, currency).categories();
    }

    /**
     * The dashboard's expense figures from one query: the {@link #categoryBreakdown} and the same per-category
     * sums split into fixed and variable categories.
     */
    public Spending spending(long userId, LocalDate from, LocalDate to, String currency) {
        List<TransactionRepository.CategoryTotal> totals =
                transactionRepository.sumAmountByCategoryAndPeriod(userId, currency, from, to);
        BigDecimal grandTotal = totals.stream()
                .map(TransactionRepository.CategoryTotal::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (grandTotal.compareTo(BigDecimal.ZERO) == 0) {
            return new Spending(List.of(), KindSplit.NONE);
        }
        BigDecimal[] percentages = distributePercentages(
                totals.stream().map(TransactionRepository.CategoryTotal::getTotal).toList(), grandTotal);
        List<CategoryBreakdown> breakdown = new ArrayList<>(totals.size());
        for (int i = 0; i < totals.size(); i++) {
            Integer slot = totals.get(i).getColorSlot();
            breakdown.add(new CategoryBreakdown(totals.get(i).getCategoryName(), totals.get(i).getTotal(),
                    percentages[i], slot != null ? slot : 1));
        }
        return new Spending(breakdown, kindSplit(totals, grandTotal));
    }

    /** Fixed and variable sums of {@code totals}, with shares that add up to exactly 100.00. */
    private static KindSplit kindSplit(List<TransactionRepository.CategoryTotal> totals, BigDecimal grandTotal) {
        BigDecimal fixed = totals.stream()
                .filter(total -> total.getKind() == CategoryKind.FIXED)
                .map(TransactionRepository.CategoryTotal::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal variable = grandTotal.subtract(fixed);
        BigDecimal[] percentages = distributePercentages(List.of(fixed, variable), grandTotal);
        return new KindSplit(fixed, variable, percentages[0], percentages[1]);
    }

    /**
     * Splits 100% across {@code amounts} using the largest-remainder method
     * (Hare-Niemeyer): each row's exact percentage is floored to 2 decimals,
     * then the leftover hundredths are handed out one cent at a time to the
     * rows with the largest fractional remainder, so the rounded values
     * always sum to exactly 100.00 regardless of how the amounts divide.
     * Ties in remainder are broken by original row order.
     */
    private static BigDecimal[] distributePercentages(List<BigDecimal> amounts, BigDecimal grandTotal) {
        int rowCount = amounts.size();
        BigDecimal[] flooredPercentages = new BigDecimal[rowCount];
        BigDecimal[] remainders = new BigDecimal[rowCount];
        BigDecimal flooredSum = BigDecimal.ZERO;
        for (int i = 0; i < rowCount; i++) {
            BigDecimal exactPercentage = amounts.get(i)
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
        return flooredPercentages;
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

    /** The period's expenses per category (before any "Others" grouping) and by kind. */
    public record Spending(List<CategoryBreakdown> categories, KindSplit kinds) {
    }

    /** Spending on fixed and on variable categories, with each one's share of the total (2 decimals). */
    public record KindSplit(BigDecimal fixed, BigDecimal variable, BigDecimal fixedPercentage,
                            BigDecimal variablePercentage) {

        /** The split of a period without expenses. */
        public static final KindSplit NONE =
                new KindSplit(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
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
