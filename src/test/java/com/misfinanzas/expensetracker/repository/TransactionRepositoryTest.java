package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class TransactionRepositoryTest {

    private static final LocalDate JUNE_FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate JUNE_TO = LocalDate.of(2026, 6, 30);

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private UserRepository userRepository;

    private long userId;
    private long otherUserId;

    @BeforeEach
    void createTwoOwners() {
        userId = Owners.create(userRepository, "a@example.com");
        otherUserId = Owners.create(userRepository, "b@example.com");
    }

    private Category category(long owner, String name, String key) {
        return categoryRepository.save(new Category(owner, name, key));
    }

    private Transaction save(long owner, TransactionType type, String amount, String currency, LocalDate date,
                             String concept, Category category) {
        return transactionRepository.save(new Transaction(owner, type, new BigDecimal(amount), currency, date,
                concept, category));
    }

    @Test
    void sumAmountByTypeAndPeriod_sumsOnlyMatchingTypeWithinRange() {
        Category groceries = category(userId, "Supermercado", "supermercado");

        save(userId, TransactionType.EXPENSE, "50.00", "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries);
        save(userId, TransactionType.EXPENSE, "30.00", "EUR", LocalDate.of(2026, 6, 20), "Carrefour", groceries);
        // Outside the period — must not be counted.
        save(userId, TransactionType.EXPENSE, "999.00", "EUR", LocalDate.of(2026, 5, 1), "Old expense", groceries);
        // Different type — must not be counted in the EXPENSE sum.
        save(userId, TransactionType.INCOME, "1500.00", "EUR", LocalDate.of(2026, 6, 15), "Salary", null);

        BigDecimal totalExpenses = transactionRepository.sumAmountByTypeAndPeriod(
                userId, TransactionType.EXPENSE, "EUR", JUNE_FROM, JUNE_TO);
        BigDecimal totalIncome = transactionRepository.sumAmountByTypeAndPeriod(
                userId, TransactionType.INCOME, "EUR", JUNE_FROM, JUNE_TO);

        assertThat(totalExpenses).isEqualByComparingTo("80.00");
        assertThat(totalIncome).isEqualByComparingTo("1500.00");
    }

    @Test
    void sumAmountByTypeAndPeriod_returnsZero_whenNoTransactionsMatch() {
        BigDecimal total = transactionRepository.sumAmountByTypeAndPeriod(
                userId, TransactionType.EXPENSE, "EUR", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));

        assertThat(total).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void sumAmountByCategoryAndPeriod_groupsExpensesByCategory() {
        Category groceries = category(userId, "Supermercado", "supermercado");
        Category transport = category(userId, "Transporte", "transporte");

        save(userId, TransactionType.EXPENSE, "50.00", "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries);
        save(userId, TransactionType.EXPENSE, "30.00", "EUR", LocalDate.of(2026, 6, 12), "Carrefour", groceries);
        save(userId, TransactionType.EXPENSE, "20.00", "EUR", LocalDate.of(2026, 6, 15), "Bus pass", transport);
        // Income has no category and must not appear in the breakdown.
        save(userId, TransactionType.INCOME, "1500.00", "EUR", LocalDate.of(2026, 6, 1), "Salary", null);

        List<TransactionRepository.CategoryTotal> breakdown = transactionRepository
                .sumAmountByCategoryAndPeriod(userId, "EUR", JUNE_FROM, JUNE_TO);

        assertThat(breakdown).hasSize(2);
        assertThat(breakdown)
                .filteredOn(row -> row.getCategoryName().equals("Supermercado"))
                .first()
                .satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("80.00"));
        assertThat(breakdown)
                .filteredOn(row -> row.getCategoryName().equals("Transporte"))
                .first()
                .satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("20.00"));
    }

    @Test
    void sumAmountByCategoryAndPeriod_carriesEachCategorysKind() {
        Category rent = category(userId, "Alquiler", "alquiler");
        rent.setKind(CategoryKind.FIXED);
        categoryRepository.save(rent);
        Category leisure = category(userId, "Ocio", "ocio");
        save(userId, TransactionType.EXPENSE, "700.00", "EUR", LocalDate.of(2026, 6, 1), "Junio", rent);
        save(userId, TransactionType.EXPENSE, "25.00", "EUR", LocalDate.of(2026, 6, 14), "Cine", leisure);

        assertThat(transactionRepository.sumAmountByCategoryAndPeriod(userId, "EUR", JUNE_FROM, JUNE_TO))
                .extracting(TransactionRepository.CategoryTotal::getCategoryName,
                        TransactionRepository.CategoryTotal::getKind)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("Alquiler", CategoryKind.FIXED),
                        org.assertj.core.groups.Tuple.tuple("Ocio", CategoryKind.VARIABLE));
    }

    @Test
    void sumQueries_neverMixCurrencies() {
        Category groceries = category(userId, "Supermercado", "supermercado");
        save(userId, TransactionType.EXPENSE, "50.00", "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries);
        save(userId, TransactionType.EXPENSE, "70.00", "USD", LocalDate.of(2026, 6, 11), "Walmart", groceries);
        save(userId, TransactionType.INCOME, "900.00", "USD", LocalDate.of(2026, 6, 12), "Freelance", null);

        assertThat(transactionRepository.sumAmountByTypeAndPeriod(userId, TransactionType.EXPENSE, "EUR",
                JUNE_FROM, JUNE_TO)).isEqualByComparingTo("50.00");
        assertThat(transactionRepository.sumAmountByTypeAndPeriod(userId, TransactionType.EXPENSE, "USD",
                JUNE_FROM, JUNE_TO)).isEqualByComparingTo("70.00");
        assertThat(transactionRepository.sumAmountByTypeAndPeriod(userId, TransactionType.INCOME, "EUR",
                JUNE_FROM, JUNE_TO)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(transactionRepository.sumAmountByCategoryAndPeriod(userId, "USD", JUNE_FROM, JUNE_TO))
                .singleElement()
                .satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("70.00"));
    }

    @Test
    void findCurrenciesByPeriod_returnsDistinctCurrenciesMostUsedFirst() {
        save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 10), "A", null);
        save(userId, TransactionType.INCOME, "1.00", "USD", LocalDate.of(2026, 6, 11), "B", null);
        save(userId, TransactionType.INCOME, "1.00", "USD", LocalDate.of(2026, 6, 12), "C", null);
        // Outside the period — its currency must not be listed.
        save(userId, TransactionType.INCOME, "1.00", "GBP", LocalDate.of(2026, 5, 31), "D", null);

        assertThat(transactionRepository.findCurrenciesByPeriod(userId, JUNE_FROM, JUNE_TO))
                .containsExactly("USD", "EUR");
    }

    @Test
    void findByUserIdAndDateBetween_ordersByDateThenIdDescending() {
        Transaction older = save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 1), "Older", null);
        Transaction sameDayFirst = save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 10),
                "Same day first", null);
        Transaction sameDaySecond = save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 10),
                "Same day second", null);
        Transaction newest = save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 20), "Newest",
                null);

        assertThat(transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(userId, JUNE_FROM, JUNE_TO))
                .extracting(Transaction::getId)
                .containsExactly(newest.getId(), sameDaySecond.getId(), sameDayFirst.getId(), older.getId());
    }

    @Test
    void findByUserIdAndNormalizedKey_returnsExistingCategory() {
        category(userId, "Supermercado", "supermercado");

        Optional<Category> found = categoryRepository.findByUserIdAndNormalizedKey(userId, "supermercado");
        Optional<Category> notFound = categoryRepository.findByUserIdAndNormalizedKey(userId, "farmacia");

        assertThat(found).isPresent();
        assertThat(found.get().getDisplayName()).isEqualTo("Supermercado");
        assertThat(notFound).isEmpty();
    }

    // ---------- tenant isolation: another user's rows are invisible to every query ----------

    @Test
    void aggregatesCountOnlyTheCallersRows() {
        Category mine = category(userId, "Supermercado", "supermercado");
        Category theirs = category(otherUserId, "Supermercado", "supermercado");
        save(userId, TransactionType.EXPENSE, "10.00", "EUR", LocalDate.of(2026, 6, 10), "Mine", mine);
        save(otherUserId, TransactionType.EXPENSE, "987654.32", "EUR", LocalDate.of(2026, 6, 10), "Theirs", theirs);
        save(otherUserId, TransactionType.INCOME, "5.00", "USD", LocalDate.of(2026, 6, 11), "Theirs USD", null);

        assertThat(transactionRepository.sumAmountByTypeAndPeriod(userId, TransactionType.EXPENSE, "EUR",
                JUNE_FROM, JUNE_TO)).isEqualByComparingTo("10.00");
        assertThat(transactionRepository.sumAmountByCategoryAndPeriod(userId, "EUR", JUNE_FROM, JUNE_TO))
                .singleElement().satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("10.00"));
        assertThat(transactionRepository.findCurrenciesByPeriod(userId, JUNE_FROM, JUNE_TO)).containsExactly("EUR");
        assertThat(transactionRepository.sumByCurrencyAndTypeInPeriod(userId, JUNE_FROM, JUNE_TO))
                .singleElement().satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("10.00"));
        assertThat(transactionRepository.sumExpensesByCategoryAndMonth(userId, "EUR", JUNE_FROM, JUNE_TO))
                .singleElement().satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("10.00"));
        assertThat(transactionRepository.sumExpensesByConceptAndMonth(userId, "EUR", JUNE_FROM, JUNE_TO))
                .extracting(TransactionRepository.ConceptMonthTotal::getConcept).containsExactly("Mine");
        assertThat(transactionRepository.findEarliestExpenseDate(userId, "EUR")).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(transactionRepository.findEarliestExpenseDate(otherUserId, "USD")).isNull();
        assertThat(transactionRepository.findTop5ByUserIdAndTypeAndCurrencyAndDateBetweenOrderByAmountDescIdDesc(
                userId, TransactionType.EXPENSE, "EUR", JUNE_FROM, JUNE_TO))
                .extracting(Transaction::getConcept).containsExactly("Mine");
        assertThat(transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(userId, JUNE_FROM, JUNE_TO))
                .extracting(Transaction::getConcept).containsExactly("Mine");
        assertThat(transactionRepository.countByUserId(userId)).isEqualTo(1);
    }

    @Test
    void existsByUserIdSeesOnlyTheUsersOwnTransactions() {
        assertThat(transactionRepository.existsByUserId(userId)).isFalse();
        save(otherUserId, TransactionType.EXPENSE, "10.00", "EUR", LocalDate.of(2026, 6, 10), "Theirs", null);
        assertThat(transactionRepository.existsByUserId(userId)).isFalse();

        save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 1), "Mine", null);

        assertThat(transactionRepository.existsByUserId(userId)).isTrue();
    }

    @Test
    void findAndDeleteByIdOnlyReachTheOwnersRow() {
        Transaction mine = save(userId, TransactionType.INCOME, "1.00", "EUR", LocalDate.of(2026, 6, 1), "Mine", null);

        assertThat(transactionRepository.findByIdAndUserId(mine.getId(), otherUserId)).isEmpty();
        assertThat(transactionRepository.deleteByIdAndUserId(mine.getId(), otherUserId)).isZero();
        assertThat(transactionRepository.findByIdAndUserId(mine.getId(), userId)).isPresent();

        assertThat(transactionRepository.deleteByIdAndUserId(mine.getId(), userId)).isEqualTo(1);
        assertThat(transactionRepository.findByIdAndUserId(mine.getId(), userId)).isEmpty();
    }

    @Test
    void categoriesAreScopedAndTheSameNameIsAllowedPerUser() {
        category(userId, "Supermercado", "supermercado");
        category(otherUserId, "Supermercado", "supermercado");
        category(otherUserId, "Zapatos", "zapatos");

        assertThat(categoryRepository.findByUserIdOrderByDisplayNameAsc(userId))
                .extracting(Category::getDisplayName).containsExactly("Supermercado");
        assertThat(categoryRepository.findByUserIdOrderByDisplayNameAsc(otherUserId))
                .extracting(Category::getDisplayName).containsExactly("Supermercado", "Zapatos");
        Long othersId = categoryRepository.findByUserIdAndNormalizedKey(otherUserId, "zapatos").orElseThrow().getId();
        assertThat(categoryRepository.findByIdAndUserId(othersId, userId)).isEmpty();
        assertThat(categoryRepository.findByUserIdAndNormalizedKey(userId, "zapatos")).isEmpty();
    }

    @Test
    void deleteAllByUserIdOnlyTouchesThatUser() {
        Category mine = category(userId, "Supermercado", "supermercado");
        Category theirs = category(otherUserId, "Supermercado", "supermercado");
        save(userId, TransactionType.EXPENSE, "1.00", "EUR", LocalDate.of(2026, 6, 1), "Mine", mine);
        save(otherUserId, TransactionType.EXPENSE, "2.00", "EUR", LocalDate.of(2026, 6, 1), "Theirs", theirs);

        assertThat(transactionRepository.deleteAllByUserId(userId)).isEqualTo(1);
        assertThat(categoryRepository.deleteAllByUserId(userId)).isEqualTo(1);

        assertThat(transactionRepository.countByUserId(userId)).isZero();
        assertThat(transactionRepository.countByUserId(otherUserId)).isEqualTo(1);
        assertThat(categoryRepository.findByUserIdOrderByDisplayNameAsc(otherUserId)).hasSize(1);
    }
}
