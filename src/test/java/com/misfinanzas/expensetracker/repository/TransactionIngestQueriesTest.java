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

/** The two lookups the ingest service uses to avoid creating the same expense twice (spec R16). */
@DataJpaTest
class TransactionIngestQueriesTest {

    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");
    private static final Instant WINDOW_START = NOW.minusSeconds(120);
    private static final LocalDate DAY = LocalDate.of(2026, 10, 20);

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

    private Transaction ingested(long owner, Category category, String amount, String currency, LocalDate date,
                                 String key, String merchant, Instant createdAt) {
        return em.persistAndFlush(Transaction.ingested(owner, new BigDecimal(amount), currency, date, merchant,
                category, key, merchant, createdAt));
    }

    private List<Transaction> window(long owner, String merchant, String amount, String currency, LocalDate date) {
        return transactions.findIngestedSince(owner, merchant, new BigDecimal(amount), currency, date, WINDOW_START);
    }

    @Test
    void findsAnIngestKeyOnlyForItsOwner() {
        Transaction mine = ingested(userA, categoryA, "10.00", "EUR", DAY, "k1", "bar", NOW);
        Transaction theirs = ingested(userB, categoryB, "10.00", "EUR", DAY, "k1", "bar", NOW);

        assertThat(transactions.findByUserIdAndIngestKey(userA, "k1")).get().isEqualTo(mine);
        assertThat(transactions.findByUserIdAndIngestKey(userB, "k1")).get().isEqualTo(theirs);
        assertThat(transactions.findByUserIdAndIngestKey(userA, "other")).isEmpty();
    }

    @Test
    void aManualRowHasNoIngestKeyToFind() {
        em.persistAndFlush(new Transaction(userA, TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR", DAY, "x",
                categoryA));

        assertThat(transactions.findByUserIdAndIngestKey(userA, "x")).isEmpty();
    }

    @Test
    void theWindowFindsMatchingIngestRowsNewestFirst() {
        Transaction older = ingested(userA, categoryA, "10.00", "EUR", DAY, null, "bar", NOW.minusSeconds(100));
        Transaction newer = ingested(userA, categoryA, "10.00", "EUR", DAY, null, "bar", NOW.minusSeconds(10));

        assertThat(window(userA, "bar", "10.00", "EUR", DAY)).containsExactly(newer, older);
    }

    @Test
    void theWindowIgnoresRowsThatDifferInAnyComparedField() {
        ingested(userA, categoryA, "10.00", "EUR", DAY, null, "bar", NOW.minusSeconds(10));

        assertThat(window(userA, "cafe", "10.00", "EUR", DAY)).isEmpty();
        assertThat(window(userA, "bar", "10.01", "EUR", DAY)).isEmpty();
        assertThat(window(userA, "bar", "10.00", "USD", DAY)).isEmpty();
        assertThat(window(userA, "bar", "10.00", "EUR", DAY.plusDays(1))).isEmpty();
        assertThat(window(userA, "bar", "10.00", "EUR", DAY)).hasSize(1);
    }

    @Test
    void theWindowEndsTwoMinutesBack() {
        ingested(userA, categoryA, "10.00", "EUR", DAY, null, "bar", WINDOW_START);

        assertThat(window(userA, "bar", "10.00", "EUR", DAY)).isEmpty();

        Transaction inside = ingested(userA, categoryA, "10.00", "EUR", DAY, null, "bar", WINDOW_START.plusSeconds(1));
        assertThat(window(userA, "bar", "10.00", "EUR", DAY)).containsExactly(inside);
    }

    @Test
    void theWindowNeverMatchesAnotherUsersRowOrAManualOne() {
        ingested(userB, categoryB, "10.00", "EUR", DAY, null, "bar", NOW.minusSeconds(10));
        em.persistAndFlush(new Transaction(userA, TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR", DAY, "bar",
                categoryA));

        assertThat(window(userA, "bar", "10.00", "EUR", DAY)).isEmpty();
        assertThat(window(userB, "bar", "10.00", "EUR", DAY)).hasSize(1);
    }
}
