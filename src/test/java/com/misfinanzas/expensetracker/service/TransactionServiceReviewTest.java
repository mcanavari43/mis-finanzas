package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The review flag of ingested expenses (spec R21, R22, R25): cleared by an edit or by marking it reviewed. */
class TransactionServiceReviewTest {

    private static final long USER = 7L;
    private static final long OTHER = 8L;
    private static final LocalDate DAY = LocalDate.of(2026, 6, 1);

    private final TransactionRepository transactionRepository = mock(TransactionRepository.class);
    private final CategoryNormalizer categories = mock(CategoryNormalizer.class);
    private final TransactionService service = new TransactionService(transactionRepository, categories,
            mock(TransactionSeriesRepository.class), mock(PlatformTransactionManager.class));

    private static Transaction flagged() {
        return Transaction.ingested(USER, new BigDecimal("12.50"), "EUR", DAY, "Mercadona", null, null,
                "mercadona", Instant.parse("2026-06-01T10:00:00Z"));
    }

    private static TransactionCommand command(String category) {
        return new TransactionCommand(new BigDecimal("12.00"), "EUR", DAY, "Mercadona", category);
    }

    @Test
    void anEditClearsTheFlagOfAnIngestedExpense() {
        Transaction ingested = flagged();
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(ingested));
        when(categories.resolve(USER, "Supermercado")).thenReturn(new Category(USER, "Supermercado", "s"));
        when(transactionRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(service.edit(USER, 1L, command("Supermercado")).isNeedsReview()).isFalse();
    }

    @Test
    void anEditOfAManualExpenseLeavesItUnflagged() {
        Transaction manual = new Transaction(USER, TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR", DAY,
                "Old", null);
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(manual));
        when(categories.resolve(USER, "Supermercado")).thenReturn(new Category(USER, "Supermercado", "s"));
        when(transactionRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(service.edit(USER, 1L, command("Supermercado")).isNeedsReview()).isFalse();
    }

    @Test
    void aFailedEditLeavesTheFlagSet() {
        Transaction ingested = flagged();
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(ingested));
        when(categories.resolve(USER, "Boom")).thenThrow(new IllegalArgumentException("boom"));

        assertThatThrownBy(() -> service.edit(USER, 1L, command("Boom")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ingested.isNeedsReview()).isTrue();
    }

    @Test
    void markReviewedClearsTheFlagAndIsIdempotent() {
        Transaction ingested = flagged();
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(ingested));
        when(transactionRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        service.markReviewed(USER, 1L);
        service.markReviewed(USER, 1L);

        assertThat(ingested.isNeedsReview()).isFalse();
    }

    @Test
    void markReviewedOfAnotherUsersIdIsNotFoundAndChangesNothing() {
        when(transactionRepository.findByIdAndUserId(1L, OTHER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markReviewed(OTHER, 1L)).isInstanceOf(NoSuchElementException.class);
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void theReviewQueriesAreScopedToTheUserAndRange() {
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.findNeedingReview(USER, DAY, to)).thenReturn(List.of(flagged()));
        when(transactionRepository.countNeedingReview(USER, DAY, to)).thenReturn(3L);

        assertThat(service.transactionsNeedingReview(USER, DAY, to)).hasSize(1);
        assertThat(service.reviewCount(USER, DAY, to)).isEqualTo(3L);
    }
}
