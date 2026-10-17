package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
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
import java.util.Map;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

@DataJpaTest
class BudgetServiceTest {

    private static final YearMonth AUGUST = YearMonth.of(2026, 8);
    private static final YearMonth OCTOBER = YearMonth.of(2026, 10);
    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);
    private static final YearMonth DECEMBER = YearMonth.of(2026, 12);

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private BudgetService service;
    private long userId;
    private long otherUserId;
    private Category ocio;

    @BeforeEach
    void setUp() {
        service = new BudgetService(budgetRepository, categoryRepository, transactionManager);
        userId = Owners.create(userRepository, "a@example.com");
        otherUserId = Owners.create(userRepository, "b@example.com");
        ocio = categoryRepository.save(new Category(userId, "Ocio", "ocio"));
    }

    private BigDecimal limitIn(YearMonth month) {
        return service.limitsInForce(userId, "EUR", month).get(ocio.getId());
    }

    /** A limit that predates versioning: the migration's backfill, which applies to every month. */
    private void backfilledLimit(String limit) {
        budgetRepository.save(new CategoryBudget(userId, ocio, "EUR", CategoryBudget.FROM_THE_BEGINNING,
                new BigDecimal(limit)));
    }

    private static Map<Long, BigDecimal> blankFor(Category category) {
        Map<Long, BigDecimal> limits = new HashMap<>();
        limits.put(category.getId(), null);
        return limits;
    }

    @Test
    void save_createsTheVersionOfThatMonthAndUpdatesItWhenSavedAgain() {
        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("150"));
        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("175.5"));
        service.save(userId, ocio.getId(), "USD", NOVEMBER, new BigDecimal("100"));

        assertThat(service.findAll(userId)).hasSize(2);
        assertThat(limitIn(NOVEMBER)).isEqualByComparingTo("175.50");
        assertThat(budgetRepository.findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(userId, ocio.getId(),
                "EUR", LocalDate.of(2026, 11, 1))).isPresent();
        assertThat(service.limitsInForce(userId, "USD", NOVEMBER).get(ocio.getId())).isEqualByComparingTo("100.00");
    }

    @Test
    void editingNovemberLeavesOctoberAndEveryEarlierMonthUnchanged() {
        backfilledLimit("100");

        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("200"));

        assertThat(limitIn(AUGUST)).isEqualByComparingTo("100.00");
        assertThat(limitIn(OCTOBER)).isEqualByComparingTo("100.00");
        assertThat(limitIn(NOVEMBER)).isEqualByComparingTo("200.00");
    }

    @Test
    void decemberInheritsNovember() {
        backfilledLimit("100");
        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("200"));

        assertThat(limitIn(DECEMBER)).isEqualByComparingTo("200.00");
        assertThat(limitIn(YearMonth.of(2027, 6))).isEqualByComparingTo("200.00");
    }

    @Test
    void editingOctoberWithAnExistingNovemberVersionLeavesNovemberUnchanged() {
        backfilledLimit("100");
        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("200"));

        service.save(userId, ocio.getId(), "EUR", OCTOBER, new BigDecimal("120"));

        assertThat(limitIn(AUGUST)).isEqualByComparingTo("100.00");
        assertThat(limitIn(OCTOBER)).isEqualByComparingTo("120.00");
        assertThat(limitIn(NOVEMBER)).isEqualByComparingTo("200.00");
    }

    @Test
    void aBlankInNovemberIsATombstoneFromNovemberAndEarlierMonthsKeepTheirLimit() {
        backfilledLimit("100");

        service.saveMonthlyLimits(userId, "EUR", NOVEMBER, blankFor(ocio));

        assertThat(limitIn(OCTOBER)).isEqualByComparingTo("100.00");
        assertThat(limitIn(NOVEMBER)).isNull();
        assertThat(limitIn(DECEMBER)).isNull();
        assertThat(budgetRepository.findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(userId, ocio.getId(),
                "EUR", LocalDate.of(2026, 11, 1))).get().extracting(CategoryBudget::isTombstone).isEqualTo(true);
    }

    @Test
    void aLimitSavedAfterATombstoneBringsTheBudgetBack() {
        backfilledLimit("100");
        service.saveMonthlyLimits(userId, "EUR", NOVEMBER, blankFor(ocio));

        service.save(userId, ocio.getId(), "EUR", DECEMBER, new BigDecimal("80"));

        assertThat(limitIn(NOVEMBER)).isNull();
        assertThat(limitIn(DECEMBER)).isEqualByComparingTo("80.00");
    }

    @Test
    void savingTheLimitThatAlreadyAppliesWritesNothing() {
        backfilledLimit("100");

        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("100"));
        service.save(userId, ocio.getId(), "EUR", DECEMBER, new BigDecimal("100.00"));

        assertThat(service.findAll(userId)).as("no noise rows").hasSize(1);
    }

    @Test
    void aBlankWhereThereIsNoBudgetWritesNothing() {
        service.saveMonthlyLimits(userId, "EUR", NOVEMBER, blankFor(ocio));
        assertThat(service.findAll(userId)).isEmpty();

        backfilledLimit("100");
        service.saveMonthlyLimits(userId, "EUR", NOVEMBER, blankFor(ocio));
        service.saveMonthlyLimits(userId, "EUR", DECEMBER, blankFor(ocio));

        assertThat(service.findAll(userId)).as("the backfilled row and one tombstone").hasSize(2);
    }

    @Test
    void backfilledRowsApplyToEveryPastMonth() {
        backfilledLimit("100");

        assertThat(limitIn(YearMonth.of(1900, 1))).isEqualByComparingTo("100.00");
        assertThat(limitIn(YearMonth.of(2019, 3))).isEqualByComparingTo("100.00");
        assertThat(limitIn(YearMonth.of(2200, 12))).isEqualByComparingTo("100.00");
    }

    @Test
    void anotherUsersBudgetsAndCategoriesAreNotFound() {
        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("150"));

        assertThatThrownBy(() -> service.save(otherUserId, ocio.getId(), "EUR", NOVEMBER, BigDecimal.TEN))
                .isInstanceOf(NoSuchElementException.class); // B cannot budget A's category

        assertThat(service.findAll(otherUserId)).isEmpty();
        assertThat(service.limitsInForce(otherUserId, "EUR", NOVEMBER)).isEmpty();
        assertThat(service.categories(otherUserId)).isEmpty();
        assertThat(service.findAll(userId)).singleElement()
                .satisfies(kept -> assertThat(kept.getMonthlyLimit()).isEqualByComparingTo("150.00"));
        assertThat(service.categories(userId)).extracting(Category::getDisplayName).containsExactly("Ocio");
        assertThatThrownBy(() -> service.save(userId, 999L, "EUR", NOVEMBER, BigDecimal.TEN))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void saveMonthlyLimits_setsUpdatesAndRemovesTheBudgetsOfOneCurrencyFromTheMonth() {
        Category ropa = categoryRepository.save(new Category(userId, "Ropa", "ropa"));
        Category casa = categoryRepository.save(new Category(userId, "Casa", "casa"));
        service.save(userId, ropa.getId(), "EUR", AUGUST, new BigDecimal("50"));
        service.save(userId, casa.getId(), "EUR", AUGUST, new BigDecimal("70"));
        service.save(userId, ropa.getId(), "USD", AUGUST, new BigDecimal("40"));

        Map<Long, BigDecimal> limits = new HashMap<>();
        limits.put(ocio.getId(), new BigDecimal("120.5")); // new
        limits.put(ropa.getId(), null);                    // empty: no budget from November
        limits.put(casa.getId(), new BigDecimal("90"));    // changed
        service.saveMonthlyLimits(userId, "EUR", NOVEMBER, limits);

        Map<Long, BigDecimal> november = service.limitsInForce(userId, "EUR", NOVEMBER);
        assertThat(november).containsOnlyKeys(ocio.getId(), casa.getId());
        assertThat(november.get(ocio.getId())).isEqualByComparingTo("120.50");
        assertThat(november.get(casa.getId())).isEqualByComparingTo("90.00");
        Map<Long, BigDecimal> october = service.limitsInForce(userId, "EUR", OCTOBER);
        assertThat(october).as("October is as it was").containsOnlyKeys(ropa.getId(), casa.getId());
        assertThat(october.get(casa.getId())).isEqualByComparingTo("70.00");
        assertThat(service.limitsInForce(userId, "USD", NOVEMBER)).as("other currencies are untouched").hasSize(1);
    }

    @Test
    void saveMonthlyLimits_withAnotherUsersCategoryChangesNothing() {
        Category theirs = categoryRepository.save(new Category(otherUserId, "Suyo", "suyo"));
        Map<Long, BigDecimal> limits = new HashMap<>();
        limits.put(ocio.getId(), new BigDecimal("10"));
        limits.put(theirs.getId(), new BigDecimal("10"));

        assertThatThrownBy(() -> service.saveMonthlyLimits(userId, "EUR", NOVEMBER, limits))
                .isInstanceOf(NoSuchElementException.class);
        assertThat(service.findAll(userId)).as("checked before anything is written").isEmpty();
        assertThat(service.findAll(otherUserId)).isEmpty();
    }

    @Test
    void findAll_listsEveryVersionOfEveryCurrency() {
        backfilledLimit("100");
        service.save(userId, ocio.getId(), "EUR", NOVEMBER, new BigDecimal("200"));
        service.save(userId, ocio.getId(), "USD", NOVEMBER, new BigDecimal("30"));

        assertThat(service.findAll(userId)).extracting(CategoryBudget::getCurrency, CategoryBudget::getEffectiveFrom)
                .containsExactly(
                        tuple("EUR", CategoryBudget.FROM_THE_BEGINNING),
                        tuple("EUR", LocalDate.of(2026, 11, 1)),
                        tuple("USD", LocalDate.of(2026, 11, 1)));
    }
}
