package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.service.TransactionService.CurrencySummary;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** The ledger's range filter, ordering and per-currency summary run in the database. */
@DataJpaTest
class LedgerQueriesTest {

    private static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate TO = LocalDate.of(2026, 6, 30);

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private UserRepository userRepository;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "ledger@example.com");
    }

    private Transaction save(TransactionType type, String amount, String currency, LocalDate date, String concept,
                             Category category) {
        return transactionRepository.save(new Transaction(userId, type, new BigDecimal(amount), currency, date, concept,
                category));
    }

    @Test
    void findByDateBetween_isInclusive_andOrdersByDateThenIdDescending() {
        Category food = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        Transaction first = save(TransactionType.EXPENSE, "1.00", "EUR", FROM, "First day", food);
        Transaction lastA = save(TransactionType.EXPENSE, "1.00", "EUR", TO, "Last day A", food);
        Transaction lastB = save(TransactionType.EXPENSE, "1.00", "EUR", TO, "Last day B", food);
        save(TransactionType.EXPENSE, "1.00", "EUR", FROM.minusDays(1), "Before", food);
        save(TransactionType.EXPENSE, "1.00", "EUR", TO.plusDays(1), "After", food);

        assertThat(transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(userId, FROM, TO))
                .extracting(Transaction::getId)
                .containsExactly(lastB.getId(), lastA.getId(), first.getId());
    }

    @Test
    void ledgerSummary_givesOneLinePerCurrency_neverMixingAmounts() {
        Category food = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        save(TransactionType.INCOME, "2400.00", "EUR", FROM, "Salary", null);
        save(TransactionType.EXPENSE, "40.00", "EUR", FROM.plusDays(3), "Mercadona", food);
        save(TransactionType.EXPENSE, "10.50", "EUR", FROM.plusDays(4), "Lidl", food);
        save(TransactionType.EXPENSE, "99.00", "USD", FROM.plusDays(5), "Joe's Pizza", food);
        save(TransactionType.EXPENSE, "500.00", "EUR", TO.plusDays(1), "Next month", food);

        TransactionService service = new TransactionService(transactionRepository, null, null, null);

        assertThat(service.ledgerSummary(userId, FROM, TO))
                .usingRecursiveFieldByFieldElementComparator(
                        org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration.builder()
                                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).build())
                .containsExactly(
                        new CurrencySummary("EUR", new BigDecimal("2400.00"), new BigDecimal("50.50"), 3),
                        new CurrencySummary("USD", BigDecimal.ZERO, new BigDecimal("99.00"), 1));
    }

    @Test
    void ledgerSummary_isEmpty_whenRangeHasNoRows() {
        assertThat(new TransactionService(transactionRepository, null, null, null).ledgerSummary(userId, FROM, TO)).isEmpty();
    }
}
