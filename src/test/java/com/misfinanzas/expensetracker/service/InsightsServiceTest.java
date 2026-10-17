package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.InsightsService.BudgetProgress;
import com.misfinanzas.expensetracker.service.InsightsService.BudgetState;
import com.misfinanzas.expensetracker.service.InsightsService.CategoryInsight;
import com.misfinanzas.expensetracker.service.InsightsService.Message;
import com.misfinanzas.expensetracker.service.InsightsService.MonthlyInsights;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the real grouped queries on H2; everything is scoped to one month and one currency. */
@DataJpaTest
class InsightsServiceTest {

    private static final YearMonth JUNE = YearMonth.of(2026, 6);

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @Autowired
    private UserRepository userRepository;

    private static final LocalDate BEGINNING = CategoryBudget.FROM_THE_BEGINNING;

    private InsightsService service;
    private long userId;
    private final Map<String, Category> categories = new HashMap<>();

    @BeforeEach
    void setUp() {
        service = new InsightsService(transactionRepository, budgetRepository,
                List.of("Restaurantes", "Ócio", " ropa "));
        userId = Owners.create(userRepository, "insights@example.com");
    }

    private Category category(String name) {
        return categories.computeIfAbsent(name,
                n -> categoryRepository.save(new Category(userId, n, CategoryNormalizer.normalize(n))));
    }

    private void expense(YearMonth month, int day, String amount, String concept, String category, String currency) {
        transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal(amount), currency,
                month.atDay(day), concept, category(category)));
    }

    private void expense(YearMonth month, int day, String amount, String concept, String category) {
        expense(month, day, amount, concept, category, "EUR");
    }

    private static CategoryInsight find(MonthlyInsights insights, String name) {
        return insights.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void zeroHistory_showsSharesButNoComparisons() {
        expense(JUNE, 3, "75.00", "Mercadona", "Supermercado");
        expense(JUNE, 9, "25.00", "Bar Manolo", "Restaurantes");

        MonthlyInsights insights = service.insights(userId, JUNE, "EUR");

        assertThat(insights.totalSpent()).isEqualByComparingTo("100.00");
        CategoryInsight food = find(insights, "Supermercado");
        assertThat(food.sharePercent()).isEqualTo(75);
        assertThat(food.previous()).isNull();
        assertThat(food.previousChangePercent()).isNull();
        assertThat(food.average()).isNull();
        assertThat(food.averageChangePercent()).isNull();
        assertThat(insights.highlights()).extracting(Message::type).containsExactly(Message.TOP_CATEGORY);
        assertThat(insights.cutBacks()).isEmpty();
        assertThat(insights.recurringCharges()).isEmpty();
    }

    @Test
    void singleMonthOfHistory_comparesWithPreviousMonthAndItsAverage() {
        expense(JUNE.minusMonths(1), 5, "100.00", "VIPS", "Restaurantes");
        expense(JUNE, 5, "150.00", "VIPS", "Restaurantes");

        CategoryInsight restaurants = find(service.insights(userId, JUNE, "EUR"), "Restaurantes");

        assertThat(restaurants.previous()).isEqualByComparingTo("100.00");
        assertThat(restaurants.previousChange()).isEqualByComparingTo("50.00");
        assertThat(restaurants.previousChangePercent()).isEqualTo(50);
        assertThat(restaurants.average()).isEqualByComparingTo("100.00");
        assertThat(restaurants.averageChangePercent()).isEqualTo(50);
    }

    @Test
    void trailingAverage_countsEmptyMonthsOnlyAfterHistoryStarts_andNeverDividesByZero() {
        expense(JUNE.minusMonths(3), 2, "60.00", "Cines", "Ocio");
        expense(JUNE.minusMonths(2), 2, "10.00", "Mercadona", "Supermercado");
        expense(JUNE, 2, "30.00", "Cines", "Ocio");
        expense(JUNE, 4, "20.00", "Mercadona", "Supermercado");

        MonthlyInsights insights = service.insights(userId, JUNE, "EUR");

        CategoryInsight ocio = find(insights, "Ocio");
        assertThat(ocio.average()).isEqualByComparingTo("20.00"); // 60 / 3 months of history
        assertThat(ocio.previous()).isEqualByComparingTo("0");
        assertThat(ocio.previousChange()).isEqualByComparingTo("30.00");
        assertThat(ocio.previousChangePercent()).isNull(); // no division by a zero base
    }

    @Test
    void currencies_areNeverMixed() {
        expense(JUNE, 1, "40.00", "Mercadona", "Supermercado");
        expense(JUNE, 2, "500.00", "Macy's", "Ropa", "USD");
        expense(JUNE.minusMonths(1), 2, "900.00", "Hotel", "Supermercado", "USD");
        budgetRepository.save(new CategoryBudget(userId, category("Ropa"), "USD", BEGINNING, new BigDecimal("100.00")));

        MonthlyInsights eur = service.insights(userId, JUNE, "EUR");
        MonthlyInsights usd = service.insights(userId, JUNE, "USD");

        assertThat(eur.totalSpent()).isEqualByComparingTo("40.00");
        assertThat(eur.categories()).extracting(CategoryInsight::name).containsExactly("Supermercado");
        assertThat(eur.largestExpenses()).extracting(Transaction::getCurrency).containsOnly("EUR");
        assertThat(eur.budgets()).isEmpty();
        assertThat(find(eur, "Supermercado").average()).isNull();

        assertThat(usd.totalSpent()).isEqualByComparingTo("500.00");
        assertThat(usd.budgets()).extracting(BudgetProgress::state).containsExactly(BudgetState.OVER);
    }

    @Test
    void recurringDetection_needsThreeOfFourMonthsWithin15Percent() {
        for (int back = 0; back < 3; back++) {
            YearMonth month = JUNE.minusMonths(back);
            expense(month, 15, "12.99", "Netflix", "Suscripciones");
            expense(month, 20, back == 0 ? "34.50" : "30.00", "gimnasio ", "Ocio"); // +15% exactly
            expense(month, 21, back == 0 ? "34.80" : "30.00", "Club pádel", "Ocio"); // +16%
        }
        expense(JUNE, 9, "9.99", "Spotify", "Suscripciones");
        expense(JUNE.minusMonths(1), 9, "9.99", "SPOTIFY", "Suscripciones"); // only two months

        MonthlyInsights insights = service.insights(userId, JUNE, "EUR");

        assertThat(insights.recurringCharges())
                .extracting(InsightsService.RecurringCharge::concept)
                .containsExactly("gimnasio", "Netflix");
        assertThat(insights.recurringTotal()).isEqualByComparingTo("42.99");
        assertThat(insights.highlights()).extracting(Message::type).contains(Message.RECURRING);

        assertThat(InsightsService.recurringMonthlyCost(List.of(new BigDecimal("10"), new BigDecimal("10"))))
                .isNull();
        assertThat(InsightsService.recurringMonthlyCost(
                List.of(new BigDecimal("10"), new BigDecimal("8.50"), new BigDecimal("11.50"))))
                .isEqualByComparingTo("10.00");
    }

    @Test
    void cutBacks_listOverBudgetFirst_thenOnlyDiscretionaryCategoriesAboveAverage() {
        YearMonth may = JUNE.minusMonths(1);
        expense(may, 1, "800.00", "Alquiler", "Vivienda");
        expense(may, 2, "100.00", "Cines", "Ocio");
        expense(may, 3, "100.00", "VIPS", "Restaurantes");
        expense(may, 4, "300.00", "Mercadona", "Supermercado");
        expense(JUNE, 1, "1200.00", "Alquiler", "Vivienda");     // +50%, essential
        expense(JUNE, 2, "130.00", "Cines", "Ocio");             // +30%, discretionary
        expense(JUNE, 3, "180.00", "VIPS", "Restaurantes");      // +80%, discretionary
        expense(JUNE, 4, "450.00", "Mercadona", "Supermercado"); // over budget
        budgetRepository.save(new CategoryBudget(userId, category("Supermercado"), "EUR", BEGINNING, new BigDecimal("400.00")));

        MonthlyInsights insights = service.insights(userId, JUNE, "EUR");

        assertThat(insights.cutBacks()).extracting(m -> m.args()[0])
                .containsExactly("Supermercado", "Restaurantes", "Ocio");
        assertThat(insights.cutBacks().getFirst().type()).isEqualTo(Message.OVER_BUDGET);
        assertThat(find(insights, "Vivienda").discretionary()).isFalse();
        assertThat(find(insights, "Ocio").discretionary()).isTrue(); // "Ócio" in config, matched by normalized key
    }

    @Test
    void budgetStates_switchAt80AndAbove100Percent() {
        BigDecimal limit = new BigDecimal("100.00");

        assertThat(BudgetState.of(new BigDecimal("79.00"), limit)).isEqualTo(BudgetState.OK);
        assertThat(BudgetState.of(new BigDecimal("79.99"), limit)).isEqualTo(BudgetState.OK);
        assertThat(BudgetState.of(new BigDecimal("80.00"), limit)).isEqualTo(BudgetState.WARNING);
        assertThat(BudgetState.of(new BigDecimal("100.00"), limit)).isEqualTo(BudgetState.WARNING);
        assertThat(BudgetState.of(new BigDecimal("101.00"), limit)).isEqualTo(BudgetState.OVER);
    }

    @Test
    void budgetStates_compareExactly_atSubCentBoundaries() {
        BigDecimal limit = new BigDecimal("100");

        assertThat(BudgetState.of(new BigDecimal("100.00001"), limit)).isEqualTo(BudgetState.OVER);
        assertThat(BudgetState.of(new BigDecimal("100.0000000"), limit)).isEqualTo(BudgetState.WARNING);
        assertThat(BudgetState.of(new BigDecimal("79.9999999"), limit)).isEqualTo(BudgetState.OK);
        assertThat(BudgetState.of(new BigDecimal("80.0000001"), limit)).isEqualTo(BudgetState.WARNING);
        // 1/3 of a cent over a limit that does not divide evenly.
        assertThat(BudgetState.of(new BigDecimal("33.334"), new BigDecimal("33.33"))).isEqualTo(BudgetState.OVER);
    }

    @Test
    void recurringDetection_ignoresConceptsBoughtSeveralTimesAMonth() {
        for (int back = 0; back < 4; back++) {
            YearMonth month = JUNE.minusMonths(back);
            // Three grocery runs a month with an almost constant monthly total.
            expense(month, 3, "40.00", "Mercadona", "Supermercado");
            expense(month, 12, "40.00", "Mercadona", "Supermercado");
            expense(month, 24, "40.00", "mercadona ", "Supermercado");
            expense(month, 15, "12.99", "Netflix", "Suscripciones");
        }
        // A double charge disqualifies that month only; three single months remain.
        expense(JUNE.minusMonths(2), 16, "12.99", "Netflix", "Suscripciones");

        MonthlyInsights insights = service.insights(userId, JUNE, "EUR");

        assertThat(insights.recurringCharges()).extracting(InsightsService.RecurringCharge::concept)
                .containsExactly("Netflix");
        assertThat(insights.recurringCharges().getFirst().monthsSeen()).isEqualTo(3);
    }

    @Test
    void recurringDetection_neverGroupsExpensesWithoutDescription() {
        for (int back = 0; back < 4; back++) {
            YearMonth month = JUNE.minusMonths(back);
            // One undescribed expense a month, in unrelated categories, at a near-constant amount.
            expense(month, 10, "50.00", "", back % 2 == 0 ? "Ocio" : "Farmacia");
            expense(month, 15, "12.99", "Netflix", "Suscripciones");
        }

        MonthlyInsights insights = service.insights(userId, JUNE, "EUR");

        assertThat(insights.recurringCharges()).extracting(InsightsService.RecurringCharge::concept)
                .containsExactly("Netflix");
        assertThat(insights.largestExpenses()).extracting(Transaction::getConcept).contains("");
    }

    @Test
    void history_startsAtTheFirstExpenseEver_evenBeforeTheTrailingWindow() {
        expense(JUNE.minusMonths(9), 2, "60.00", "Cines", "Ocio");
        expense(JUNE, 2, "30.00", "Cines", "Ocio");

        CategoryInsight ocio = find(service.insights(userId, JUNE, "EUR"), "Ocio");

        // Six quiet months of history, not "no history".
        assertThat(ocio.average()).isEqualByComparingTo("0.00");
        assertThat(ocio.averageChange()).isEqualByComparingTo("30.00");
        assertThat(ocio.averageChangePercent()).isNull();
        assertThat(ocio.previous()).isEqualByComparingTo("0");
    }

    @Test
    void januaryTrailingWindow_reachesBackIntoThePreviousYear() {
        YearMonth january = YearMonth.of(2026, 1);
        expense(YearMonth.of(2025, 7), 2, "60.00", "Cines", "Ocio");
        expense(YearMonth.of(2025, 12), 2, "60.00", "Cines", "Ocio");
        expense(january, 2, "30.00", "Cines", "Ocio");

        CategoryInsight ocio = find(service.insights(userId, january, "EUR"), "Ocio");

        assertThat(ocio.previous()).isEqualByComparingTo("60.00");
        assertThat(ocio.previousChangePercent()).isEqualTo(-50);
        assertThat(ocio.average()).isEqualByComparingTo("20.00"); // (60 + 60) / 6
        assertThat(ocio.averageChangePercent()).isEqualTo(50);
    }

    @Test
    void budgetProgress_reportsSpentLimitPercentAndCappedBar() {
        expense(JUNE, 2, "79.00", "Cines", "Ocio");
        expense(JUNE, 3, "101.00", "VIPS", "Restaurantes");
        budgetRepository.save(new CategoryBudget(userId, category("Ocio"), "EUR", BEGINNING, new BigDecimal("100.00")));
        budgetRepository.save(new CategoryBudget(userId, category("Restaurantes"), "EUR", BEGINNING, new BigDecimal("100.00")));
        budgetRepository.save(new CategoryBudget(userId, category("Ropa"), "EUR", BEGINNING, new BigDecimal("50.00")));

        List<BudgetProgress> budgets = service.insights(userId, JUNE, "EUR").budgets();

        assertThat(budgets).extracting(BudgetProgress::categoryName)
                .containsExactly("Restaurantes", "Ocio", "Ropa");
        assertThat(budgets).extracting(BudgetProgress::percent).containsExactly(101, 79, 0);
        assertThat(budgets).extracting(BudgetProgress::state)
                .containsExactly(BudgetState.OVER, BudgetState.OK, BudgetState.OK);
        assertThat(budgets.getFirst().barPercent()).isEqualTo(100);
    }

    @Test
    void anotherUsersExpensesAndBudgetsNeverReachTheInsights() {
        expense(JUNE, 3, "75.00", "Mercadona", "Supermercado");
        long otherUserId = Owners.create(userRepository, "other@example.com");
        Category theirs = categoryRepository.save(new Category(otherUserId, "Supermercado", "supermercado"));
        transactionRepository.save(new Transaction(otherUserId, TransactionType.EXPENSE, new BigDecimal("987654.32"),
                "EUR", JUNE.atDay(4), "Theirs", theirs));
        budgetRepository.save(new CategoryBudget(otherUserId, theirs, "EUR", BEGINNING, new BigDecimal("1.00")));

        MonthlyInsights mine = service.insights(userId, JUNE, "EUR");
        MonthlyInsights theirsOnly = service.insights(otherUserId, JUNE, "EUR");

        assertThat(mine.totalSpent()).isEqualByComparingTo("75.00");
        assertThat(mine.largestExpenses()).extracting(Transaction::getConcept).containsExactly("Mercadona");
        assertThat(mine.budgets()).isEmpty();
        assertThat(theirsOnly.totalSpent()).isEqualByComparingTo("987654.32");
        assertThat(theirsOnly.budgets()).hasSize(1);
    }

    @Test
    void budgetProgress_usesTheLimitInForceInTheViewedMonth() {
        expense(JUNE.minusMonths(1), 2, "90.00", "Cines", "Ocio");
        expense(JUNE, 2, "90.00", "Cines", "Ocio");
        budgetRepository.save(new CategoryBudget(userId, category("Ocio"), "EUR", BEGINNING, new BigDecimal("100.00")));
        budgetRepository.save(new CategoryBudget(userId, category("Ocio"), "EUR", JUNE.atDay(1),
                new BigDecimal("300.00")));

        assertThat(service.insights(userId, JUNE.minusMonths(1), "EUR").budgets())
                .extracting(BudgetProgress::limit).singleElement().satisfies(limit ->
                        assertThat(limit).isEqualByComparingTo("100.00"));
        assertThat(service.insights(userId, JUNE, "EUR").budgets())
                .extracting(BudgetProgress::limit).singleElement().satisfies(limit ->
                        assertThat(limit).isEqualByComparingTo("300.00"));
        assertThat(service.insights(userId, JUNE.plusMonths(2), "EUR").budgets())
                .as("a later month inherits the latest version")
                .extracting(BudgetProgress::limit).singleElement().satisfies(limit ->
                        assertThat(limit).isEqualByComparingTo("300.00"));
    }

    @Test
    void budgetProgress_hasNoBudgetFromATombstoneOnAndKeepsEarlierMonths() {
        budgetRepository.save(new CategoryBudget(userId, category("Ocio"), "EUR", BEGINNING, new BigDecimal("100.00")));
        budgetRepository.save(new CategoryBudget(userId, category("Ocio"), "EUR", JUNE.atDay(1), null));

        assertThat(service.insights(userId, JUNE.minusMonths(1), "EUR").budgets()).hasSize(1);
        assertThat(service.insights(userId, JUNE, "EUR").budgets()).isEmpty();
        assertThat(service.insights(userId, JUNE.plusMonths(1), "EUR").budgets()).isEmpty();
    }
}
