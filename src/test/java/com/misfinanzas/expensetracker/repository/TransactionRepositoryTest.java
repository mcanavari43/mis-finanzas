package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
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

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Test
    void sumAmountByTypeAndPeriod_sumsOnlyMatchingTypeWithinRange() {
        Category groceries = categoryRepository.save(new Category("Supermercado", "supermercado"));

        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("50.00"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("30.00"),
                "EUR", LocalDate.of(2026, 6, 20), "Carrefour", groceries));
        // Outside the period — must not be counted.
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("999.00"),
                "EUR", LocalDate.of(2026, 5, 1), "Old expense", groceries));
        // Different type — must not be counted in the EXPENSE sum.
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("1500.00"),
                "EUR", LocalDate.of(2026, 6, 15), "Salary", null));

        BigDecimal totalExpenses = transactionRepository.sumAmountByTypeAndPeriod(
                TransactionType.EXPENSE, "EUR", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));
        BigDecimal totalIncome = transactionRepository.sumAmountByTypeAndPeriod(
                TransactionType.INCOME, "EUR", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));

        assertThat(totalExpenses).isEqualByComparingTo("80.00");
        assertThat(totalIncome).isEqualByComparingTo("1500.00");
    }

    @Test
    void sumAmountByTypeAndPeriod_returnsZero_whenNoTransactionsMatch() {
        BigDecimal total = transactionRepository.sumAmountByTypeAndPeriod(
                TransactionType.EXPENSE, "EUR", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));

        assertThat(total).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void sumAmountByCategoryAndPeriod_groupsExpensesByCategory() {
        Category groceries = categoryRepository.save(new Category("Supermercado", "supermercado"));
        Category transport = categoryRepository.save(new Category("Transporte", "transporte"));

        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("50.00"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("30.00"),
                "EUR", LocalDate.of(2026, 6, 12), "Carrefour", groceries));
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("20.00"),
                "EUR", LocalDate.of(2026, 6, 15), "Bus pass", transport));
        // Income has no category and must not appear in the breakdown.
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("1500.00"),
                "EUR", LocalDate.of(2026, 6, 1), "Salary", null));

        List<TransactionRepository.CategoryTotal> breakdown = transactionRepository
                .sumAmountByCategoryAndPeriod("EUR", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));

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
    void sumQueries_neverMixCurrencies() {
        Category groceries = categoryRepository.save(new Category("Supermercado", "supermercado"));
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("50.00"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal("70.00"),
                "USD", LocalDate.of(2026, 6, 11), "Walmart", groceries));
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("900.00"),
                "USD", LocalDate.of(2026, 6, 12), "Freelance", null));

        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);

        assertThat(transactionRepository.sumAmountByTypeAndPeriod(TransactionType.EXPENSE, "EUR", from, to))
                .isEqualByComparingTo("50.00");
        assertThat(transactionRepository.sumAmountByTypeAndPeriod(TransactionType.EXPENSE, "USD", from, to))
                .isEqualByComparingTo("70.00");
        assertThat(transactionRepository.sumAmountByTypeAndPeriod(TransactionType.INCOME, "EUR", from, to))
                .isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(transactionRepository.sumAmountByCategoryAndPeriod("USD", from, to))
                .singleElement()
                .satisfies(row -> assertThat(row.getTotal()).isEqualByComparingTo("70.00"));
    }

    @Test
    void findCurrenciesByPeriod_returnsDistinctCurrenciesMostUsedFirst() {
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("1.00"),
                "EUR", LocalDate.of(2026, 6, 10), "A", null));
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("1.00"),
                "USD", LocalDate.of(2026, 6, 11), "B", null));
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("1.00"),
                "USD", LocalDate.of(2026, 6, 12), "C", null));
        // Outside the period — its currency must not be listed.
        transactionRepository.save(new Transaction(TransactionType.INCOME, new BigDecimal("1.00"),
                "GBP", LocalDate.of(2026, 5, 31), "D", null));

        assertThat(transactionRepository.findCurrenciesByPeriod(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30)))
                .containsExactly("USD", "EUR");
    }

    @Test
    void findAllByOrderByDateDescIdDesc_ordersByDateThenIdDescending() {
        Transaction older = transactionRepository.save(new Transaction(TransactionType.INCOME,
                new BigDecimal("1.00"), "EUR", LocalDate.of(2026, 6, 1), "Older", null));
        Transaction sameDayFirst = transactionRepository.save(new Transaction(TransactionType.INCOME,
                new BigDecimal("1.00"), "EUR", LocalDate.of(2026, 6, 10), "Same day first", null));
        Transaction sameDaySecond = transactionRepository.save(new Transaction(TransactionType.INCOME,
                new BigDecimal("1.00"), "EUR", LocalDate.of(2026, 6, 10), "Same day second", null));
        Transaction newest = transactionRepository.save(new Transaction(TransactionType.INCOME,
                new BigDecimal("1.00"), "EUR", LocalDate.of(2026, 6, 20), "Newest", null));

        assertThat(transactionRepository.findAllByOrderByDateDescIdDesc())
                .extracting(Transaction::getId)
                .containsExactly(newest.getId(), sameDaySecond.getId(), sameDayFirst.getId(), older.getId());
    }

    @Test
    void findByNormalizedKey_returnsExistingCategory() {
        categoryRepository.save(new Category("Supermercado", "supermercado"));

        Optional<Category> found = categoryRepository.findByNormalizedKey("supermercado");
        Optional<Category> notFound = categoryRepository.findByNormalizedKey("farmacia");

        assertThat(found).isPresent();
        assertThat(found.get().getDisplayName()).isEqualTo("Supermercado");
        assertThat(notFound).isEmpty();
    }
}
