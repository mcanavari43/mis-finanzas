package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository.CategoryTotal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private CategoryNormalizer categoryNormalizer;

    @Test
    void save_expense_resolvesCategoryThroughNormalizerBeforePersisting() {
        Category groceries = new Category("Supermercado", "supermercado");
        when(categoryNormalizer.resolve("Supermercado")).thenReturn(groceries);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        Transaction saved = service.save(TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", "Supermercado"));

        assertThat(saved.getCategory()).isSameAs(groceries);
        verify(categoryNormalizer).resolve("Supermercado");
    }

    @Test
    void save_income_neverTouchesCategoryNormalizer_categoryIsNull() {
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        Transaction saved = service.save(TransactionType.INCOME, new TransactionCommand(
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), "Salary", null));

        assertThat(saved.getCategory()).isNull();
        verifyNoInteractions(categoryNormalizer);
    }

    @Test
    void save_expense_withNullCategoryName_throwsIllegalArgumentException() {
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        assertThatThrownBy(() -> service.save(TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category is required for an expense");
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void save_expense_withBlankCategoryName_throwsIllegalArgumentException() {
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        assertThatThrownBy(() -> service.save(TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", "   ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category is required for an expense");
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void edit_updatesFieldsAndReResolvesCategory_forExpense() {
        Category oldCategory = new Category("Farmacia", "farmacia");
        Transaction existing = new Transaction(TransactionType.EXPENSE, new BigDecimal("10.00"),
                "EUR", LocalDate.of(2026, 6, 1), "Old concept", oldCategory);
        Category newCategory = new Category("Supermercado", "supermercado");
        when(transactionRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(categoryNormalizer.resolve("Supermercado")).thenReturn(newCategory);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        Transaction edited = service.edit(1L, new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado"));

        assertThat(edited.getAmount()).isEqualByComparingTo("25.00");
        assertThat(edited.getDate()).isEqualTo(LocalDate.of(2026, 6, 15));
        assertThat(edited.getConcept()).isEqualTo("Mercadona");
        assertThat(edited.getCategory()).isSameAs(newCategory);
    }

    @Test
    void edit_unknownId_throwsNoSuchElementException() {
        when(transactionRepository.findById(99L)).thenReturn(Optional.empty());
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        assertThatThrownBy(() -> service.edit(99L, new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado")))
                .isInstanceOf(NoSuchElementException.class);
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void delete_delegatesToRepositoryDeleteById() {
        when(transactionRepository.findById(7L)).thenReturn(Optional.of(
                new Transaction(TransactionType.INCOME, new BigDecimal("10.00"), "EUR",
                        LocalDate.of(2026, 6, 1), "Concept", null)));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        service.delete(7L);

        verify(transactionRepository).deleteById(7L);
    }

    @Test
    void delete_unknownId_throwsNoSuchElementException() {
        when(transactionRepository.findById(404L)).thenReturn(Optional.empty());
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        assertThatThrownBy(() -> service.delete(404L))
                .isInstanceOf(NoSuchElementException.class);
        verify(transactionRepository, never()).deleteById(any());
    }

    @Test
    void incomeAndExpenseTotals_delegateToRepositoryPerType() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByTypeAndPeriod(TransactionType.INCOME, "EUR", from, to))
                .thenReturn(new BigDecimal("1500.00"));
        when(transactionRepository.sumAmountByTypeAndPeriod(TransactionType.EXPENSE, "EUR", from, to))
                .thenReturn(new BigDecimal("100.00"));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        assertThat(service.incomeTotal(from, to, "EUR")).isEqualByComparingTo("1500.00");
        assertThat(service.expenseTotal(from, to, "EUR")).isEqualByComparingTo("100.00");
    }

    @Test
    void categoryBreakdown_percentagesSumToWholeOfTotalExpenses() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod("EUR", from, to)).thenReturn(List.of(
                new FakeCategoryTotal(1L, "Supermercado", new BigDecimal("50.00")),
                new FakeCategoryTotal(2L, "Transporte", new BigDecimal("30.00")),
                new FakeCategoryTotal(3L, "Ocio", new BigDecimal("20.00"))));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        List<TransactionService.CategoryBreakdown> breakdown = service.categoryBreakdown(from, to, "EUR");

        BigDecimal percentageSum = breakdown.stream()
                .map(TransactionService.CategoryBreakdown::percentage)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(percentageSum).isEqualByComparingTo("100.00");
        assertThat(breakdown)
                .filteredOn(item -> item.categoryName().equals("Supermercado"))
                .first()
                .satisfies(item -> assertThat(item.percentage()).isEqualByComparingTo("50.00"));
    }

    @Test
    void categoryBreakdown_nonEvenlyDivisibleSplit_percentagesSumToExactlyOneHundred() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod("EUR", from, to)).thenReturn(List.of(
                new FakeCategoryTotal(1L, "Supermercado", new BigDecimal("100.00")),
                new FakeCategoryTotal(2L, "Transporte", new BigDecimal("100.00")),
                new FakeCategoryTotal(3L, "Ocio", new BigDecimal("100.00"))));
        TransactionService service = new TransactionService(transactionRepository, categoryNormalizer);

        List<TransactionService.CategoryBreakdown> breakdown = service.categoryBreakdown(from, to, "EUR");

        BigDecimal percentageSum = breakdown.stream()
                .map(TransactionService.CategoryBreakdown::percentage)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(percentageSum).isEqualByComparingTo("100.00");
        // Largest-remainder method: all three rows tie on remainder, so the
        // leftover cent goes to the first row in original order (deterministic tie-break).
        assertThat(breakdown.get(0).percentage()).isEqualByComparingTo("33.34");
        assertThat(breakdown.get(1).percentage()).isEqualByComparingTo("33.33");
        assertThat(breakdown.get(2).percentage()).isEqualByComparingTo("33.33");
    }

    private record FakeCategoryTotal(Long categoryId, String categoryName,
                                      BigDecimal total) implements CategoryTotal {
        @Override
        public Long getCategoryId() {
            return categoryId;
        }

        @Override
        public String getCategoryName() {
            return categoryName;
        }

        @Override
        public BigDecimal getTotal() {
            return total;
        }
    }
}
