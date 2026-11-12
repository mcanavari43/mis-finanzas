package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository.CategoryTotal;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    private static final long USER = 7L;
    private static final long OTHER = 8L;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private CategoryNormalizer categoryNormalizer;

    @Mock
    private TransactionSeriesRepository seriesRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private TransactionService service() {
        return new TransactionService(transactionRepository, categoryNormalizer, seriesRepository, transactionManager);
    }

    @Test
    void hasTransactions_asksTheRepositoryForThatUserOnly() {
        when(transactionRepository.existsByUserId(USER)).thenReturn(true);
        when(transactionRepository.existsByUserId(OTHER)).thenReturn(false);
        TransactionService service = service();

        assertThat(service.hasTransactions(USER)).isTrue();
        assertThat(service.hasTransactions(OTHER)).isFalse();
    }

    @Test
    void save_expense_resolvesCategoryThroughNormalizerBeforePersisting() {
        Category groceries = new Category(USER, "Supermercado", "supermercado");
        when(categoryNormalizer.resolve(USER, "Supermercado")).thenReturn(groceries);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction saved = service.save(USER, TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", "Supermercado"));

        assertThat(saved.getCategory()).isSameAs(groceries);
        verify(categoryNormalizer).resolve(USER, "Supermercado");
    }

    @Test
    void save_income_neverTouchesCategoryNormalizer_categoryIsNull() {
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction saved = service.save(USER, TransactionType.INCOME, new TransactionCommand(
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), "Salary", null));

        assertThat(saved.getCategory()).isNull();
        verifyNoInteractions(categoryNormalizer);
    }

    @Test
    void save_and_edit_storeAMissingOrBlankDescriptionAsATrimmedEmptyString() {
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction missing = service.save(USER, TransactionType.INCOME, new TransactionCommand(
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), null, null));
        Transaction blank = service.save(USER, TransactionType.INCOME, new TransactionCommand(
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), "   ", null));
        Transaction existing = new Transaction(USER, TransactionType.INCOME, new BigDecimal("1500.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Salary", null);
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(existing));
        Transaction edited = service.edit(USER, 1L, new TransactionCommand(
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), null, null));

        assertThat(missing.getConcept()).isNotNull().isEmpty();
        assertThat(blank.getConcept()).isEmpty();
        assertThat(edited.getConcept()).isNotNull().isEmpty();
    }

    @Test
    void transactionCommand_trimsTheDescription() {
        assertThat(new TransactionCommand(BigDecimal.ONE, "EUR", LocalDate.of(2026, 6, 1), "  Salary ", null)
                .concept()).isEqualTo("Salary");
    }

    @Test
    void save_expense_withNullCategoryName_throwsIllegalArgumentException() {
        TransactionService service = service();

        assertThatThrownBy(() -> service.save(USER, TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category is required for an expense");
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void save_expense_withBlankCategoryName_throwsIllegalArgumentException() {
        TransactionService service = service();

        assertThatThrownBy(() -> service.save(USER, TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", "   ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category is required for an expense");
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void edit_updatesFieldsAndReResolvesCategory_forExpense() {
        Category oldCategory = new Category(USER, "Farmacia", "farmacia");
        Transaction existing = new Transaction(USER, TransactionType.EXPENSE, new BigDecimal("10.00"),
                "EUR", LocalDate.of(2026, 6, 1), "Old concept", oldCategory);
        Category newCategory = new Category(USER, "Supermercado", "supermercado");
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(existing));
        when(categoryNormalizer.resolve(USER, "Supermercado")).thenReturn(newCategory);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction edited = service.edit(USER, 1L, new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado"));

        assertThat(edited.getAmount()).isEqualByComparingTo("25.00");
        assertThat(edited.getDate()).isEqualTo(LocalDate.of(2026, 6, 15));
        assertThat(edited.getConcept()).isEqualTo("Mercadona");
        assertThat(edited.getCategory()).isSameAs(newCategory);
    }

    @Test
    void edit_unknownId_throwsNoSuchElementException() {
        when(transactionRepository.findByIdAndUserId(99L, USER)).thenReturn(Optional.empty());
        TransactionService service = service();

        assertThatThrownBy(() -> service.edit(USER, 99L, new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado")))
                .isInstanceOf(NoSuchElementException.class);
        verify(transactionRepository, never()).save(any());
    }

    private static TransactionCommand expenseWith(Long categoryId, String newCategoryName) {
        return new TransactionCommand(new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona",
                categoryId, newCategoryName);
    }

    @Test
    void save_expense_withASelectedCategoryId_usesThatCategoryOfTheUser() {
        Category groceries = new Category(USER, "Supermercado", "supermercado");
        when(categoryNormalizer.find(USER, 5L)).thenReturn(groceries);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction saved = service.save(USER, TransactionType.EXPENSE, expenseWith(5L, null));

        assertThat(saved.getCategory()).isSameAs(groceries);
        verify(categoryNormalizer, never()).resolve(org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    void save_expense_withAForeignOrUnknownCategoryId_isNotFound_andSavesNothing() {
        when(categoryNormalizer.find(USER, 6L)).thenThrow(new NoSuchElementException("Category not found: 6"));
        TransactionService service = service();

        assertThatThrownBy(() -> service.save(USER, TransactionType.EXPENSE, expenseWith(6L, null)))
                .isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void save_expense_aNewCategoryNameWinsOverTheSelectedId_andGoesThroughTheNormalizer() {
        Category farmacia = new Category(USER, "Farmacia", "farmacia");
        when(categoryNormalizer.resolve(USER, "Farmacia")).thenReturn(farmacia);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction saved = service.save(USER, TransactionType.EXPENSE, expenseWith(5L, "Farmacia"));

        assertThat(saved.getCategory()).isSameAs(farmacia);
        verify(categoryNormalizer, never()).find(org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    void save_expense_withNeitherAnIdNorANewName_isRejected() {
        TransactionService service = service();

        assertThatThrownBy(() -> service.save(USER, TransactionType.EXPENSE, expenseWith(null, " ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category is required for an expense");
        verifyNoInteractions(transactionRepository, categoryNormalizer);
    }

    @Test
    void edit_unknownTransaction_createsNoCategory() {
        when(transactionRepository.findByIdAndUserId(99L, USER)).thenReturn(Optional.empty());
        TransactionService service = service();

        assertThatThrownBy(() -> service.edit(USER, 99L, expenseWith(null, "Nueva")))
                .isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(categoryNormalizer);
    }

    @Test
    void categories_andExistingCategory_areTheUsersOwn() {
        Category ocio = new Category(USER, "Ocio", "ocio");
        when(categoryNormalizer.categories(USER)).thenReturn(List.of(ocio));
        when(categoryNormalizer.existing(USER, "ocio")).thenReturn(Optional.of(ocio));
        TransactionService service = service();

        assertThat(service.categories(USER)).containsExactly(ocio);
        assertThat(service.existingCategory(USER, "ocio")).contains(ocio);
    }

    @Test
    void delete_deletesTheUsersRowInOneScopedStatement() {
        when(transactionRepository.findByIdAndUserId(7L, USER)).thenReturn(Optional.of(plain()));
        when(transactionRepository.deleteByIdAndUserId(7L, USER)).thenReturn(1);
        TransactionService service = service();

        service.delete(USER, 7L);

        verify(transactionRepository).deleteByIdAndUserId(7L, USER);
        verifyNoInteractions(seriesRepository);
    }

    @Test
    void delete_unknownOrForeignId_throwsNoSuchElementException_andDeletesNothing() {
        // findByIdAndUserId is unstubbed: empty for 404 and for 7 asked by OTHER (it belongs to USER).
        TransactionService service = service();

        assertThatThrownBy(() -> service.delete(USER, 404L)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.delete(OTHER, 7L, DeleteScope.THIS_AND_FOLLOWING))
                .isInstanceOf(NoSuchElementException.class);
        verify(transactionRepository, never()).deleteByIdAndUserId(any(), anyLong());
        verify(transactionRepository, never()).deleteSeriesFrom(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        verifyNoInteractions(seriesRepository);
    }

    @Test
    void save_stampsTheCallerAsOwnerAndResolvesTheCategoryInTheirScope() {
        Category groceries = new Category(OTHER, "Supermercado", "supermercado");
        when(categoryNormalizer.resolve(OTHER, "Supermercado")).thenReturn(groceries);
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TransactionService service = service();

        Transaction saved = service.save(OTHER, TransactionType.EXPENSE, new TransactionCommand(
                new BigDecimal("5.00"), "EUR", LocalDate.of(2026, 6, 10), "Dia", "Supermercado"));

        assertThat(saved.getUserId()).isEqualTo(OTHER);
        verify(categoryNormalizer, never()).resolve(eq(USER), any());
    }

    @Test
    void edit_ofAnotherUsersTransaction_isNotFoundAndNeverSaved() {
        when(transactionRepository.findByIdAndUserId(1L, OTHER)).thenReturn(Optional.empty());
        TransactionService service = service();

        assertThatThrownBy(() -> service.edit(OTHER, 1L, new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado")))
                .isInstanceOf(NoSuchElementException.class);
        verify(transactionRepository, never()).save(any());
        verifyNoInteractions(categoryNormalizer);
    }

    @Test
    void find_returnsTheUsersTransactionOrThrowsNoSuchElement() {
        Transaction mine = new Transaction(USER, TransactionType.INCOME, new BigDecimal("1.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Mine", null);
        when(transactionRepository.findByIdAndUserId(3L, USER)).thenReturn(Optional.of(mine));
        when(transactionRepository.findByIdAndUserId(3L, OTHER)).thenReturn(Optional.empty());
        TransactionService service = service();

        assertThat(service.find(USER, 3L)).isSameAs(mine);
        assertThatThrownBy(() -> service.find(OTHER, 3L)).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void periodQueriesAreAskedForTheCallersUserOnly() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(OTHER, from, to))
                .thenReturn(List.of());
        when(transactionRepository.findCurrenciesByPeriod(OTHER, from, to)).thenReturn(List.of("USD"));
        when(transactionRepository.sumByCurrencyAndTypeInPeriod(OTHER, from, to)).thenReturn(List.of());
        TransactionService service = service();

        assertThat(service.transactionsInPeriod(OTHER, from, to)).isEmpty();
        assertThat(service.currenciesInPeriod(OTHER, from, to)).containsExactly("USD");
        assertThat(service.ledgerSummary(OTHER, from, to)).isEmpty();
        verify(transactionRepository).findByUserIdAndDateBetweenOrderByDateDescIdDesc(OTHER, from, to);
        verify(transactionRepository, never()).findCurrenciesByPeriod(eq(USER), any(), any());
    }

    @Test
    void categoryNames_listsTheCallersCategoriesOnly() {
        when(categoryNormalizer.names(OTHER)).thenReturn(List.of("Zapatos", "Ocio"));
        TransactionService service = service();

        assertThat(service.categoryNames(OTHER)).containsExactly("Zapatos", "Ocio");
        verify(categoryNormalizer, never()).names(USER);
    }

    @Test
    void incomeAndExpenseTotals_delegateToRepositoryPerType() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByTypeAndPeriod(USER, TransactionType.INCOME, "EUR", from, to))
                .thenReturn(new BigDecimal("1500.00"));
        when(transactionRepository.sumAmountByTypeAndPeriod(USER, TransactionType.EXPENSE, "EUR", from, to))
                .thenReturn(new BigDecimal("100.00"));
        TransactionService service = service();

        assertThat(service.incomeTotal(USER, from, to, "EUR")).isEqualByComparingTo("1500.00");
        assertThat(service.expenseTotal(USER, from, to, "EUR")).isEqualByComparingTo("100.00");
    }

    @Test
    void categoryBreakdown_percentagesSumToWholeOfTotalExpenses() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod(USER, "EUR", from, to)).thenReturn(List.of(
                new FakeCategoryTotal(1L, "Supermercado", new BigDecimal("50.00"), 3),
                new FakeCategoryTotal(2L, "Transporte", new BigDecimal("30.00"), 11),
                new FakeCategoryTotal(3L, "Ocio", new BigDecimal("20.00"), 3)));
        TransactionService service = service();

        List<TransactionService.CategoryBreakdown> breakdown = service.categoryBreakdown(USER, from, to, "EUR");

        BigDecimal percentageSum = breakdown.stream()
                .map(TransactionService.CategoryBreakdown::percentage)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(percentageSum).isEqualByComparingTo("100.00");
        assertThat(breakdown)
                .filteredOn(item -> item.categoryName().equals("Supermercado"))
                .first()
                .satisfies(item -> assertThat(item.percentage()).isEqualByComparingTo("50.00"));
        assertThat(breakdown).as("each slice carries its category's own colour slot, shared or not")
                .extracting(TransactionService.CategoryBreakdown::categoryName,
                        TransactionService.CategoryBreakdown::colorSlot)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("Supermercado", 3),
                        org.assertj.core.groups.Tuple.tuple("Transporte", 11),
                        org.assertj.core.groups.Tuple.tuple("Ocio", 3));
    }

    @Test
    void categoryBreakdown_nonEvenlyDivisibleSplit_percentagesSumToExactlyOneHundred() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod(USER, "EUR", from, to)).thenReturn(List.of(
                new FakeCategoryTotal(1L, "Supermercado", new BigDecimal("100.00"), 1),
                new FakeCategoryTotal(2L, "Transporte", new BigDecimal("100.00"), 2),
                new FakeCategoryTotal(3L, "Ocio", new BigDecimal("100.00"), 3)));
        TransactionService service = service();

        List<TransactionService.CategoryBreakdown> breakdown = service.categoryBreakdown(USER, from, to, "EUR");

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

    @Test
    void spending_splitsEveryCategoryByKind_fromTheSameSingleQueryAsTheBreakdown() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod(USER, "EUR", from, to)).thenReturn(List.of(
                new FakeCategoryTotal(1L, "Alquiler", new BigDecimal("200.00"), 1, CategoryKind.FIXED),
                new FakeCategoryTotal(2L, "Supermercado", new BigDecimal("50.00"), 2, CategoryKind.VARIABLE),
                new FakeCategoryTotal(3L, "Internet", new BigDecimal("33.33"), 3, CategoryKind.FIXED),
                new FakeCategoryTotal(4L, "Ocio", new BigDecimal("16.67"), 4, CategoryKind.VARIABLE)));

        TransactionService.Spending spending = service().spending(USER, from, to, "EUR");

        assertThat(spending.categories()).extracting(TransactionService.CategoryBreakdown::categoryName)
                .containsExactly("Alquiler", "Supermercado", "Internet", "Ocio");
        TransactionService.KindSplit split = spending.kinds();
        assertThat(split.fixed()).isEqualByComparingTo("233.33");
        assertThat(split.variable()).isEqualByComparingTo("66.67");
        assertThat(split.fixedPercentage()).isEqualByComparingTo("77.78");
        assertThat(split.variablePercentage()).isEqualByComparingTo("22.22");
        verify(transactionRepository, times(1)).sumAmountByCategoryAndPeriod(USER, "EUR", from, to);
    }

    @Test
    void spending_aTinyVariableShareIsNotRoundedAway_andTheSharesAddUpToOneHundred() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod(USER, "EUR", from, to)).thenReturn(List.of(
                new FakeCategoryTotal(1L, "Alquiler", new BigDecimal("999.50"), 1, CategoryKind.FIXED),
                new FakeCategoryTotal(2L, "Chicles", new BigDecimal("0.50"), 2, CategoryKind.VARIABLE)));

        TransactionService.KindSplit split = service().spending(USER, from, to, "EUR").kinds();

        assertThat(split.fixedPercentage()).isEqualByComparingTo("99.95");
        assertThat(split.variablePercentage()).isEqualByComparingTo("0.05");
        assertThat(split.fixedPercentage().add(split.variablePercentage())).isEqualByComparingTo("100.00");
    }

    @Test
    void spending_withoutExpensesIsEmptyAndZero() {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionRepository.sumAmountByCategoryAndPeriod(USER, "EUR", from, to)).thenReturn(List.of());

        assertThat(service().spending(USER, from, to, "EUR"))
                .isEqualTo(new TransactionService.Spending(List.of(), TransactionService.KindSplit.NONE));
    }

    @Test
    void edit_loadsTheTransactionByIdAndUserBeforeSaving() {
        Transaction existing = new Transaction(USER, TransactionType.INCOME, new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Old", null);
        when(transactionRepository.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(existing));
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service().edit(USER, 1L, new TransactionCommand(
                new BigDecimal("12.00"), "EUR", LocalDate.of(2026, 6, 2), "New", null));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactionRepository);
        order.verify(transactionRepository).findByIdAndUserId(1L, USER);
        order.verify(transactionRepository).save(existing);
        org.mockito.Mockito.verifyNoMoreInteractions(transactionRepository);
    }

    @Test
    void delete_goesOnlyThroughTheScopedLookupAndDelete() {
        when(transactionRepository.findByIdAndUserId(7L, USER)).thenReturn(Optional.of(plain()));
        when(transactionRepository.deleteByIdAndUserId(7L, USER)).thenReturn(1);

        service().delete(USER, 7L);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactionRepository);
        order.verify(transactionRepository).findByIdAndUserId(7L, USER);
        order.verify(transactionRepository).deleteByIdAndUserId(7L, USER);
        org.mockito.Mockito.verifyNoMoreInteractions(transactionRepository);
    }

    private static Transaction plain() {
        return new Transaction(USER, TransactionType.EXPENSE, BigDecimal.TEN, "EUR", LocalDate.of(2026, 6, 1), "Cine",
                null);
    }

    private record FakeCategoryTotal(Long categoryId, String categoryName,
                                      BigDecimal total, Integer colorSlot, CategoryKind kind) implements CategoryTotal {

        FakeCategoryTotal(Long categoryId, String categoryName, BigDecimal total, Integer colorSlot) {
            this(categoryId, categoryName, total, colorSlot, CategoryKind.VARIABLE);
        }

        @Override
        public CategoryKind getKind() {
            return kind;
        }

        @Override
        public Integer getColorSlot() {
            return colorSlot;
        }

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
