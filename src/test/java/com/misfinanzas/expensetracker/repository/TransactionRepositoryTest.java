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
                TransactionType.EXPENSE, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));
        BigDecimal totalIncome = transactionRepository.sumAmountByTypeAndPeriod(
                TransactionType.INCOME, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));

        assertThat(totalExpenses).isEqualByComparingTo("80.00");
        assertThat(totalIncome).isEqualByComparingTo("1500.00");
    }

    @Test
    void sumAmountByTypeAndPeriod_returnsZero_whenNoTransactionsMatch() {
        BigDecimal total = transactionRepository.sumAmountByTypeAndPeriod(
                TransactionType.EXPENSE, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));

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
                .sumAmountByCategoryAndPeriod(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));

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
    void findByNormalizedKey_returnsExistingCategory() {
        categoryRepository.save(new Category("Supermercado", "supermercado"));

        Optional<Category> found = categoryRepository.findByNormalizedKey("supermercado");
        Optional<Category> notFound = categoryRepository.findByNormalizedKey("farmacia");

        assertThat(found).isPresent();
        assertThat(found.get().getDisplayName()).isEqualTo("Supermercado");
        assertThat(notFound).isEmpty();
    }
}
