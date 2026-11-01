package com.misfinanzas.expensetracker.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionTest {

    private static final Instant WHEN = Instant.parse("2026-10-27T10:15:30Z");

    @Test
    void aTransactionBuiltByTheConstructorsIsManualAndUnflagged() {
        Transaction transaction = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("5.00"), "EUR",
                LocalDate.of(2026, 10, 27), "Coffee", null);

        assertThat(transaction.getSource()).isEqualTo(TransactionSource.MANUAL);
        assertThat(transaction.isNeedsReview()).isFalse();
        assertThat(transaction.getIngestKey()).isNull();
        assertThat(transaction.getIngestMerchant()).isNull();
    }

    @Test
    void anIngestedExpenseIsFlaggedAndStampedWithTheGivenInstant() {
        Category category = new Category(1L, "Sin categoría", "sin categoria");

        Transaction transaction = Transaction.ingested(1L, new BigDecimal("12.50"), "EUR", LocalDate.of(2026, 10, 27),
                "Mercadona", category, "key-1", "mercadona", WHEN);

        assertThat(transaction.getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(transaction.getSource()).isEqualTo(TransactionSource.INGEST);
        assertThat(transaction.isNeedsReview()).isTrue();
        assertThat(transaction.getIngestKey()).isEqualTo("key-1");
        assertThat(transaction.getIngestMerchant()).isEqualTo("mercadona");
        assertThat(transaction.getCategory()).isSameAs(category);
        assertThat(transaction.getCreatedAt()).isEqualTo(WHEN);
        assertThat(transaction.getUpdatedAt()).isEqualTo(WHEN);
    }

    @Test
    void persistingKeepsAnExplicitCreationInstant() {
        Transaction transaction = Transaction.ingested(1L, BigDecimal.ONE, "EUR", LocalDate.of(2026, 10, 27), "x",
                null, null, null, WHEN);

        transaction.onCreate();

        assertThat(transaction.getCreatedAt()).isEqualTo(WHEN);
        assertThat(transaction.getUpdatedAt()).isEqualTo(WHEN);
    }

    @Test
    void persistingStampsBothInstantsWhenNoneWasGiven() {
        Transaction transaction = new Transaction(1L, TransactionType.INCOME, BigDecimal.TEN, "EUR",
                LocalDate.of(2026, 10, 27), "Salary", null);

        transaction.onCreate();

        assertThat(transaction.getCreatedAt()).isNotNull().isEqualTo(transaction.getUpdatedAt());
    }

    @Test
    void markReviewedClearsTheFlagAndIsIdempotent() {
        Transaction transaction = Transaction.ingested(1L, BigDecimal.ONE, "EUR", LocalDate.of(2026, 10, 27), "x",
                null, null, null, WHEN);

        transaction.markReviewed();
        transaction.markReviewed();

        assertThat(transaction.isNeedsReview()).isFalse();
    }
}
