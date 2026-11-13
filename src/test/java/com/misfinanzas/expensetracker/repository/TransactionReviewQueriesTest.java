package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The ledger "to review" filter (spec R25): only the user's own flagged rows, inside the date range. */
@DataJpaTest
class TransactionReviewQueriesTest {

    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");
    private static final LocalDate FROM = LocalDate.of(2026, 10, 1);
    private static final LocalDate TO = LocalDate.of(2026, 10, 31);

    @Autowired
    private TestEntityManager em;

    @Autowired
    private UserRepository users;

    @Autowired
    private TransactionRepository transactions;

    private long userA;
    private long userB;
    private Category categoryA;
    private Category categoryB;

    @BeforeEach
    void createOwners() {
        userA = Owners.create(users, "a@example.com");
        userB = Owners.create(users, "b@example.com");
        categoryA = em.persist(new Category(userA, "Sin categoria", "sin categoria"));
        categoryB = em.persist(new Category(userB, "Sin categoria", "sin categoria"));
    }

    private Transaction flagged(long owner, Category category, LocalDate date, String merchant) {
        return em.persistAndFlush(Transaction.ingested(owner, new BigDecimal("5.00"), "EUR", date, merchant,
                category, null, merchant, NOW));
    }

    private Transaction manual(long owner, Category category, LocalDate date) {
        return em.persistAndFlush(new Transaction(owner, TransactionType.EXPENSE, new BigDecimal("5.00"), "EUR",
                date, "manual", category));
    }

    @Test
    void listsOnlyTheUsersFlaggedRowsInTheRangeNewestFirst() {
        Transaction older = flagged(userA, categoryA, LocalDate.of(2026, 10, 2), "older");
        Transaction newer = flagged(userA, categoryA, LocalDate.of(2026, 10, 20), "newer");
        flagged(userA, categoryA, LocalDate.of(2026, 9, 30), "before the range");
        flagged(userA, categoryA, LocalDate.of(2026, 11, 1), "after the range");
        manual(userA, categoryA, LocalDate.of(2026, 10, 10));
        flagged(userB, categoryB, LocalDate.of(2026, 10, 10), "another user");
        Transaction reviewed = flagged(userA, categoryA, LocalDate.of(2026, 10, 12), "reviewed");
        reviewed.markReviewed();
        em.persistAndFlush(reviewed);

        List<Transaction> rows = transactions.findNeedingReview(userA, FROM, TO);

        assertThat(rows).containsExactly(newer, older);
    }

    @Test
    void countsTheSameRows() {
        flagged(userA, categoryA, LocalDate.of(2026, 10, 2), "one");
        flagged(userA, categoryA, LocalDate.of(2026, 10, 3), "two");
        flagged(userA, categoryA, LocalDate.of(2026, 12, 3), "out of range");
        flagged(userB, categoryB, LocalDate.of(2026, 10, 3), "another user");
        manual(userA, categoryA, LocalDate.of(2026, 10, 10));

        assertThat(transactions.countNeedingReview(userA, FROM, TO)).isEqualTo(2);
        assertThat(transactions.countNeedingReview(userB, FROM, TO)).isEqualTo(1);
    }
}
