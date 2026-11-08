package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSource;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransactionServiceIngestTest {

    private static final long USER = 7L;
    private static final Instant CREATED = Instant.parse("2026-10-20T12:00:00Z");

    private final TransactionRepository transactionRepository = mock(TransactionRepository.class);
    private final CategoryNormalizer categories = mock(CategoryNormalizer.class);
    private final TransactionService service = new TransactionService(transactionRepository, categories,
            mock(TransactionSeriesRepository.class), mock(PlatformTransactionManager.class));

    private Transaction save(TransactionCommand command, String key, String merchantKey) {
        when(transactionRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        return service.saveIngested(USER, command, key, merchantKey, CREATED);
    }

    @Test
    void savesAFlaggedIngestExpenseInTheNamedCategory() {
        Category category = new Category(USER, "Sin categoría", "sin categoria");
        when(categories.resolve(USER, "Sin categoría")).thenReturn(category);

        Transaction saved = save(new TransactionCommand(new BigDecimal("12.50"), "EUR", LocalDate.of(2026, 10, 20),
                "Mercadona - weekly", "Sin categoría"), "k1", "mercadona");

        assertThat(saved.getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(saved.getSource()).isEqualTo(TransactionSource.INGEST);
        assertThat(saved.isNeedsReview()).isTrue();
        assertThat(saved.getUserId()).isEqualTo(USER);
        assertThat(saved.getAmount()).isEqualByComparingTo("12.50");
        assertThat(saved.getCurrency()).isEqualTo("EUR");
        assertThat(saved.getDate()).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(saved.getConcept()).isEqualTo("Mercadona - weekly");
        assertThat(saved.getCategory()).isSameAs(category);
        assertThat(saved.getIngestKey()).isEqualTo("k1");
        assertThat(saved.getIngestMerchant()).isEqualTo("mercadona");
        assertThat(saved.getCreatedAt()).isEqualTo(CREATED);
        verify(transactionRepository).save(saved);
    }

    @Test
    void anExistingCategoryIdIsLookedUpForTheUserAndNoKeyIsStoredWhenNoneIsGiven() {
        Category category = new Category(USER, "Ocio", "ocio");
        when(categories.find(USER, 5L)).thenReturn(category);

        Transaction saved = save(new TransactionCommand(new BigDecimal("3.00"), "EUR", LocalDate.of(2026, 10, 20),
                "Cine", 5L, null), null, "cine");

        assertThat(saved.getCategory()).isSameAs(category);
        assertThat(saved.getIngestKey()).isNull();
        assertThat(saved.getIngestMerchant()).isEqualTo("cine");
    }

    @Test
    void aCommandWithoutAnyCategoryIsRefusedBeforeAnythingIsSaved() {
        assertThatThrownBy(() -> service.saveIngested(USER, new TransactionCommand(new BigDecimal("3.00"), "EUR",
                LocalDate.of(2026, 10, 20), "Cine", null, null), null, "cine", CREATED))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
