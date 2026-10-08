package com.misfinanzas.expensetracker.migration;

import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the portable enum storage (VARCHAR + CHECK, no vendor ENUM) on H2 in
 * PostgreSQL mode (see the test application.yml): the app boots with Hibernate {@code validate}, enum values
 * round-trip, the database rejects unknown values, and JPQL enum literals
 * still filter.
 */
@SpringBootTest
@Transactional
class EnumMappingTest {

    private static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate TO = LocalDate.of(2026, 6, 30);

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private UserRepository userRepository;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void everyTransactionTypeRoundTripsAsItsName() {
        Category groceries = categories.save(new Category(userId, "Supermercado", "supermercado"));
        Long expenseId = transactions.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal("12.50"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries)).getId();
        Long incomeId = transactions.save(new Transaction(userId, TransactionType.INCOME, new BigDecimal("900.00"),
                "EUR", LocalDate.of(2026, 6, 11), "Salary", null)).getId();
        entityManager.flush();

        assertThat(jdbc.queryForObject("SELECT type FROM transactions WHERE id = ?", String.class, expenseId))
                .isEqualTo("EXPENSE");
        assertThat(jdbc.queryForObject("SELECT type FROM transactions WHERE id = ?", String.class, incomeId))
                .isEqualTo("INCOME");
        assertThat(transactions.findByIdAndUserId(expenseId, userId).orElseThrow().getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(transactions.findByIdAndUserId(incomeId, userId).orElseThrow().getType()).isEqualTo(TransactionType.INCOME);
    }

    @Test
    void nativeInsertOfUnknownTypeIsRejectedByTheCheckConstraint() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO transactions (type, amount, currency, date, concept, user_id, created_at, updated_at)
                VALUES ('BOGUS', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_type");
    }

    @Test
    void jpqlEnumLiteralsFilterByType() {
        Category groceries = categories.save(new Category(userId, "Supermercado", "supermercado"));
        transactions.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal("40.00"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));
        transactions.save(new Transaction(userId, TransactionType.INCOME, new BigDecimal("900.00"),
                "EUR", LocalDate.of(2026, 6, 11), "Salary", null));

        // The category breakdown query filters with a JPQL enum literal (EXPENSE only).
        var breakdown = transactions.sumAmountByCategoryAndPeriod(userId, "EUR", FROM, TO);

        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).getTotal()).isEqualByComparingTo("40.00");
        assertThat(transactions.sumAmountByTypeAndPeriod(userId, TransactionType.INCOME, "EUR", FROM, TO))
                .isEqualByComparingTo("900.00");
    }
}
