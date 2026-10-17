package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository.CategoryMonthTotal;
import com.misfinanzas.expensetracker.repository.TransactionRepository.ConceptMonthTotal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Deterministic monthly insights for one month and one currency (amounts
 * are never mixed across currencies): category shares and changes, the
 * largest expenses, recurring charges, budget progress, and descriptive
 * highlights. No external calls; every aggregate comes from grouped
 * repository queries.
 *
 * <p>Rules:
 * <ul>
 *   <li>Trailing average: the six months before the selected one, counting
 *       months without spend as zero but only from the month of the first
 *       expense ever recorded in this currency (even before the window).
 *       With no such history, no average or change is shown (never a
 *       division by zero).</li>
 *   <li>Recurring: the same normalized concept charged exactly once a month
 *       in at least {@link #RECURRING_MIN_MONTHS} of the last
 *       {@link #RECURRING_WINDOW_MONTHS} months, each charge within
 *       {@link #RECURRING_TOLERANCE} of their median (the monthly cost).
 *       Months with several purchases of the concept (e.g. groceries) do not
 *       count.</li>
 *   <li>Budgets: ok below 80% of the limit, warning from 80% to 100%, over
 *       above 100%.</li>
 *   <li>"Where you could cut back": over-budget categories first, then the
 *       biggest positive deviations from the average among discretionary
 *       categories (configured by normalized name; essentials such as
 *       Vivienda or Suministros are not in the default list).</li>
 * </ul>
 */
public class InsightsService {

    static final int TRAILING_MONTHS = 6;
    static final int RECURRING_WINDOW_MONTHS = 4;
    static final int RECURRING_MIN_MONTHS = 3;
    static final BigDecimal RECURRING_TOLERANCE = new BigDecimal("0.15");
    static final int HIGHLIGHT_MIN_DEVIATION_PERCENT = 25;
    static final int MAX_CUT_BACKS = 3;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal WARNING_RATIO = new BigDecimal("0.80");

    private final TransactionRepository transactionRepository;
    private final CategoryBudgetRepository budgetRepository;
    private final Set<String> discretionaryKeys;

    public InsightsService(TransactionRepository transactionRepository, CategoryBudgetRepository budgetRepository,
                           Collection<String> discretionaryCategories) {
        this.transactionRepository = transactionRepository;
        this.budgetRepository = budgetRepository;
        this.discretionaryKeys = discretionaryCategories.stream()
                .filter(name -> name != null && !name.isBlank())
                .map(CategoryNormalizer::normalize)
                .collect(Collectors.toUnmodifiableSet());
    }

    public MonthlyInsights insights(long userId, YearMonth month, String currency) {
        List<CategoryMonthTotal> rows = transactionRepository.sumExpensesByCategoryAndMonth(userId, currency,
                month.minusMonths(TRAILING_MONTHS).atDay(1), month.atEndOfMonth());

        Map<Long, CategorySeries> series = new LinkedHashMap<>();
        for (CategoryMonthTotal row : rows) {
            YearMonth rowMonth = YearMonth.of(row.getYear(), row.getMonth());
            series.computeIfAbsent(row.getCategoryId(),
                            id -> new CategorySeries(id, row.getCategoryName(), row.getCategoryKey()))
                    .totals.merge(rowMonth, nonNull(row.getTotal()), BigDecimal::add);
        }
        // History starts at the currency's first expense ever, even before the
        // trailing window, so a quiet stretch still counts as months of zero.
        LocalDate earliest = transactionRepository.findEarliestExpenseDate(userId, currency);
        YearMonth firstDataMonth = earliest == null ? null : YearMonth.from(earliest);
        int historyMonths = firstDataMonth == null || !firstDataMonth.isBefore(month) ? 0
                : (int) Math.min(TRAILING_MONTHS, firstDataMonth.until(month, ChronoUnit.MONTHS));
        boolean previousMonthHasHistory = historyMonths > 0;

        BigDecimal totalSpent = series.values().stream()
                .map(s -> s.spentIn(month))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<CategoryInsight> categories = new ArrayList<>();
        for (CategorySeries s : series.values()) {
            BigDecimal spent = s.spentIn(month);
            if (spent.signum() <= 0) {
                continue;
            }
            BigDecimal previous = previousMonthHasHistory ? s.spentIn(month.minusMonths(1)) : null;
            BigDecimal average = null;
            if (historyMonths > 0) {
                BigDecimal sum = BigDecimal.ZERO;
                for (int i = 1; i <= historyMonths; i++) {
                    sum = sum.add(s.spentIn(month.minusMonths(i)));
                }
                average = sum.divide(BigDecimal.valueOf(historyMonths), 2, RoundingMode.HALF_UP);
            }
            categories.add(new CategoryInsight(s.name, s.key, spent, percent(spent, totalSpent),
                    previous, previous == null ? null : spent.subtract(previous), percentChange(spent, previous),
                    average, average == null ? null : spent.subtract(average), percentChange(spent, average),
                    discretionaryKeys.contains(s.key)));
        }
        categories.sort(Comparator.comparing(CategoryInsight::spent).reversed()
                .thenComparing(CategoryInsight::name));

        List<Transaction> largest = transactionRepository.findTop5ByUserIdAndTypeAndCurrencyAndDateBetweenOrderByAmountDescIdDesc(
                userId, TransactionType.EXPENSE, currency, month.atDay(1), month.atEndOfMonth());
        List<RecurringCharge> recurring = recurringCharges(userId, month, currency);
        BigDecimal recurringTotal = recurring.stream().map(RecurringCharge::monthlyCost)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        List<BudgetProgress> budgets = budgetProgress(userId, currency, month, series);

        return new MonthlyInsights(month, currency, totalSpent, categories, largest, recurring, recurringTotal,
                budgets, highlights(categories, recurring, recurringTotal, currency),
                cutBacks(categories, budgets, currency));
    }

    // ---------- Recurring charges ----------

    private List<RecurringCharge> recurringCharges(long userId, YearMonth month, String currency) {
        List<ConceptMonthTotal> rows = transactionRepository.sumExpensesByConceptAndMonth(userId, currency,
                month.minusMonths(RECURRING_WINDOW_MONTHS - 1L).atDay(1), month.atEndOfMonth());
        Map<String, Map<YearMonth, BigDecimal>> totalsByConcept = new HashMap<>();
        Map<String, Map<YearMonth, Long>> countsByConcept = new HashMap<>();
        Map<String, String> displayName = new HashMap<>();
        Map<String, YearMonth> displayMonth = new HashMap<>();
        for (ConceptMonthTotal row : rows) {
            String key = CategoryNormalizer.normalize(row.getConceptKey());
            YearMonth rowMonth = YearMonth.of(row.getYear(), row.getMonth());
            totalsByConcept.computeIfAbsent(key, k -> new TreeMap<>())
                    .merge(rowMonth, nonNull(row.getTotal()), BigDecimal::add);
            countsByConcept.computeIfAbsent(key, k -> new TreeMap<>())
                    .merge(rowMonth, row.getCount() != null ? row.getCount() : 0L, Long::sum);
            if (!displayMonth.containsKey(key) || rowMonth.isAfter(displayMonth.get(key))) {
                displayMonth.put(key, rowMonth);
                displayName.put(key, row.getConcept().trim());
            }
        }
        List<RecurringCharge> recurring = new ArrayList<>();
        totalsByConcept.forEach((key, totals) -> {
            // A subscription is charged once a month; several purchases in a
            // month (groceries, fuel) disqualify that month.
            List<BigDecimal> singleCharges = totals.entrySet().stream()
                    .filter(entry -> countsByConcept.get(key).get(entry.getKey()) == 1L)
                    .map(Map.Entry::getValue)
                    .toList();
            BigDecimal median = recurringMonthlyCost(singleCharges);
            if (median != null) {
                recurring.add(new RecurringCharge(displayName.get(key), median, singleCharges.size()));
            }
        });
        recurring.sort(Comparator.comparing(RecurringCharge::monthlyCost).reversed()
                .thenComparing(RecurringCharge::concept));
        return recurring;
    }

    /**
     * The median monthly amount when the charge counts as recurring (enough
     * months, every amount within the tolerance of the median), else null.
     */
    static BigDecimal recurringMonthlyCost(Collection<BigDecimal> monthlyTotals) {
        if (monthlyTotals.size() < RECURRING_MIN_MONTHS) {
            return null;
        }
        List<BigDecimal> sorted = monthlyTotals.stream().sorted().toList();
        int middle = sorted.size() / 2;
        BigDecimal median = sorted.size() % 2 == 1 ? sorted.get(middle)
                : sorted.get(middle - 1).add(sorted.get(middle)).divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
        if (median.signum() <= 0) {
            return null;
        }
        BigDecimal allowed = median.multiply(RECURRING_TOLERANCE);
        boolean similar = sorted.stream().allMatch(amount -> amount.subtract(median).abs().compareTo(allowed) <= 0);
        return similar ? median.setScale(2, RoundingMode.HALF_UP) : null;
    }

    // ---------- Budgets ----------

    private List<BudgetProgress> budgetProgress(long userId, String currency, YearMonth month,
                                                Map<Long, CategorySeries> series) {
        List<BudgetProgress> progress = new ArrayList<>();
        // The limits in force in the viewed month: a later edit never changes an earlier month.
        for (CategoryBudget budget : BudgetVersions.inForce(
                budgetRepository.findInForce(userId, currency, month.atDay(1))).values()) {
            if (budget.isTombstone()) {
                continue;
            }
            CategorySeries s = series.get(budget.getCategory().getId());
            BigDecimal spent = s == null ? BigDecimal.ZERO : s.spentIn(month);
            progress.add(BudgetProgress.of(budget.getCategory().getDisplayName(), spent, budget.getMonthlyLimit()));
        }
        progress.sort(Comparator.comparing(BudgetProgress::ratio).reversed()
                .thenComparing(BudgetProgress::categoryName));
        return progress;
    }

    // ---------- Highlights and cut-backs ----------

    private static List<Message> highlights(List<CategoryInsight> categories, List<RecurringCharge> recurring,
                                            BigDecimal recurringTotal, String currency) {
        List<Message> highlights = new ArrayList<>();
        categories.stream()
                .filter(c -> c.averageChangePercent() != null
                        && Math.abs(c.averageChangePercent()) >= HIGHLIGHT_MIN_DEVIATION_PERCENT)
                .sorted(Comparator.comparingInt((CategoryInsight c) -> Math.abs(c.averageChangePercent())).reversed())
                .limit(2)
                .forEach(c -> highlights.add(new Message(c.averageChangePercent() > 0
                        ? Message.ABOVE_AVERAGE : Message.BELOW_AVERAGE,
                        c.name(), c.name(), Math.abs(c.averageChangePercent()))));
        if (!recurring.isEmpty()) {
            highlights.add(new Message(Message.RECURRING, "", recurring.size(), recurringTotal, currency));
        }
        if (!categories.isEmpty()) {
            CategoryInsight top = categories.getFirst();
            highlights.add(new Message(Message.TOP_CATEGORY, top.name(), top.name(), top.sharePercent()));
        }
        return highlights;
    }

    private static List<Message> cutBacks(List<CategoryInsight> categories, List<BudgetProgress> budgets,
                                          String currency) {
        List<Message> cutBacks = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        budgets.stream()
                .filter(b -> b.state() == BudgetState.OVER)
                .limit(MAX_CUT_BACKS)
                .forEach(b -> {
                    cutBacks.add(new Message(Message.OVER_BUDGET, b.categoryName(), b.categoryName(), b.percent(),
                            b.limit(), currency, b.spent().subtract(b.limit())));
                    listed.add(b.categoryName());
                });
        categories.stream()
                .filter(CategoryInsight::discretionary)
                .filter(c -> c.averageChange() != null && c.averageChange().signum() > 0
                        && c.averageChangePercent() != null)
                .filter(c -> !listed.contains(c.name()))
                .sorted(Comparator.comparing(CategoryInsight::averageChange).reversed())
                .limit(Math.max(0, MAX_CUT_BACKS - cutBacks.size()))
                .forEach(c -> cutBacks.add(new Message(Message.CUT_ABOVE_AVERAGE, c.name(), c.name(),
                        c.averageChange(), currency, c.averageChangePercent())));
        return cutBacks;
    }

    // ---------- Helpers ----------

    private static BigDecimal nonNull(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static int percent(BigDecimal part, BigDecimal whole) {
        if (whole.signum() == 0) {
            return 0;
        }
        return part.multiply(HUNDRED).divide(whole, 0, RoundingMode.HALF_UP).intValue();
    }

    /** Percent change from {@code base} to {@code value}; null when there is no base to compare with. */
    static Integer percentChange(BigDecimal value, BigDecimal base) {
        if (base == null || base.signum() == 0) {
            return null;
        }
        return value.subtract(base).multiply(HUNDRED).divide(base, 0, RoundingMode.HALF_UP).intValue();
    }

    private static final class CategorySeries {
        private final Long id;
        private final String name;
        private final String key;
        private final Map<YearMonth, BigDecimal> totals = new HashMap<>();

        private CategorySeries(Long id, String name, String key) {
            this.id = id;
            this.name = name;
            this.key = key;
        }

        private BigDecimal spentIn(YearMonth month) {
            return totals.getOrDefault(month, BigDecimal.ZERO);
        }
    }

    // ---------- Result types ----------

    public record MonthlyInsights(YearMonth month, String currency, BigDecimal totalSpent,
                                  List<CategoryInsight> categories, List<Transaction> largestExpenses,
                                  List<RecurringCharge> recurringCharges, BigDecimal recurringTotal,
                                  List<BudgetProgress> budgets, List<Message> highlights, List<Message> cutBacks) {
    }

    /**
     * One category's figures; previous/average fields are null when there is
     * no history to compare with, and the percentages are also null when the
     * comparison base is zero.
     */
    public record CategoryInsight(String name, String key, BigDecimal spent, int sharePercent,
                                  BigDecimal previous, BigDecimal previousChange, Integer previousChangePercent,
                                  BigDecimal average, BigDecimal averageChange, Integer averageChangePercent,
                                  boolean discretionary) {
    }

    public record RecurringCharge(String concept, BigDecimal monthlyCost, int monthsSeen) {
    }

    public enum BudgetState {
        OK, WARNING, OVER;

        /** OK below 80% of the limit, WARNING from 80% up to 100% inclusive, OVER above 100%. */
        public static BudgetState of(BigDecimal spent, BigDecimal limit) {
            // Exact comparisons: rounding happens only for display.
            if (spent.compareTo(limit.multiply(WARNING_RATIO)) < 0) {
                return OK;
            }
            return spent.compareTo(limit) <= 0 ? WARNING : OVER;
        }
    }

    public record BudgetProgress(String categoryName, BigDecimal spent, BigDecimal limit, BigDecimal ratio,
                                 int percent, BudgetState state) {

        static BudgetProgress of(String categoryName, BigDecimal spent, BigDecimal limit) {
            BigDecimal ratio = spent.divide(limit, 6, RoundingMode.HALF_UP);
            int percent = ratio.multiply(HUNDRED).setScale(0, RoundingMode.HALF_UP).intValue();
            return new BudgetProgress(categoryName, spent, limit, ratio, percent, BudgetState.of(spent, limit));
        }

        /** Width of the progress bar, capped at 100%. */
        public int barPercent() {
            return Math.min(percent, 100);
        }
    }

    /**
     * A tone-independent insight: its type, the subject it is about (a
     * category name, or empty) and the MessageFormat arguments. The web layer
     * turns it into wording for the chosen tone ({@code insight.<type>.<tone>.<n>}).
     */
    public record Message(String type, String subject, Object... args) {

        public static final String ABOVE_AVERAGE = "aboveAverage";
        public static final String BELOW_AVERAGE = "belowAverage";
        public static final String RECURRING = "recurring";
        public static final String TOP_CATEGORY = "topCategory";
        public static final String OVER_BUDGET = "overBudget";
        public static final String CUT_ABOVE_AVERAGE = "cutAboveAverage";
        public static final String BUDGET_WARNING = "budgetWarning";
        public static final String BUDGET_OVER = "budgetOver";

        /** Every type with tone variants in the message bundles. */
        public static final List<String> TYPES = List.of(ABOVE_AVERAGE, BELOW_AVERAGE, RECURRING, TOP_CATEGORY,
                OVER_BUDGET, CUT_ABOVE_AVERAGE, BUDGET_WARNING, BUDGET_OVER);
    }
}
