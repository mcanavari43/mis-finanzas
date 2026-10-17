package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.Mockito.when;

/**
 * The repository's unscoped {@code save} is only safe because the service resolves the category and the
 * existing versions with the caller's id first. These tests pin that: every lookup carries the caller's id,
 * and a category that is not the caller's is refused before anything is written.
 */
@ExtendWith(MockitoExtension.class)
class BudgetServiceScopingTest {

    private static final long USER = 7L;
    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

    @Mock
    private CategoryBudgetRepository budgetRepository;

    @Mock
    private CategoryRepository categoryRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private BudgetService service() {
        return new BudgetService(budgetRepository, categoryRepository, transactionManager);
    }

    private static Category category(long id) {
        Category category = new Category(USER, "Ocio", "ocio");
        ReflectionTestUtils.setField(category, "id", id);
        return category;
    }

    @Test
    void save_resolvesTheCategoryAndTheVersionsWithTheCallersId() {
        when(categoryRepository.findByUserIdOrderByDisplayNameAsc(USER)).thenReturn(List.of(category(3L)));
        when(budgetRepository.findInForce(USER, "EUR", LocalDate.of(2026, 11, 1))).thenReturn(List.of());
        when(budgetRepository.findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(USER, 3L, "EUR",
                LocalDate.of(2026, 11, 1))).thenReturn(Optional.empty());
        when(budgetRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service().save(USER, 3L, "EUR", NOVEMBER, BigDecimal.TEN);

        verify(categoryRepository).findByUserIdOrderByDisplayNameAsc(USER);
        verify(budgetRepository).findInForce(USER, "EUR", LocalDate.of(2026, 11, 1));
        verify(budgetRepository).findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(USER, 3L, "EUR",
                LocalDate.of(2026, 11, 1));
        verify(budgetRepository).save(any(CategoryBudget.class));
    }

    @Test
    void aCategoryThatIsNotTheCallersNeverReachesSave() {
        when(categoryRepository.findByUserIdOrderByDisplayNameAsc(USER)).thenReturn(List.of(category(3L)));
        BudgetService service = service();

        assertThatThrownBy(() -> service.save(USER, 9L, "EUR", NOVEMBER, BigDecimal.TEN))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.saveMonthlyLimits(USER, "EUR", NOVEMBER, Map.of(9L, BigDecimal.TEN)))
                .isInstanceOf(NoSuchElementException.class);

        verify(budgetRepository, never()).save(any());
    }

    @Test
    void limitsInForce_readsWithTheCallersId() {
        when(budgetRepository.findInForce(USER, "EUR", LocalDate.of(2026, 11, 1))).thenReturn(List.of());

        service().limitsInForce(USER, "EUR", NOVEMBER);

        verify(budgetRepository).findInForce(USER, "EUR", LocalDate.of(2026, 11, 1));
    }

    @Test
    void aSaveThatLosesTheRaceOnTheUniqueKeyIsRetriedOnceAndUpdatesTheWinnersRowInPlace() {
        LocalDate from = LocalDate.of(2026, 11, 1);
        Category ocio = category(3L);
        CategoryBudget winner = new CategoryBudget(USER, ocio, "EUR", from, new BigDecimal("50.00"));
        when(categoryRepository.findByUserIdOrderByDisplayNameAsc(USER)).thenReturn(List.of(ocio));
        when(budgetRepository.findInForce(USER, "EUR", from)).thenReturn(List.of());
        when(budgetRepository.findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(USER, 3L, "EUR", from))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(budgetRepository.save(any()))
                .thenThrow(new DataIntegrityViolationException("uk_category_budgets_user_category_currency_month"))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service().save(USER, 3L, "EUR", NOVEMBER, new BigDecimal("10"));

        org.mockito.ArgumentCaptor<CategoryBudget> saved = forClass(CategoryBudget.class);
        verify(budgetRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues().get(1)).as("the second attempt updates the row that won").isSameAs(winner);
        assertThat(winner.getMonthlyLimit()).as("the user's save wins").isEqualByComparingTo("10.00");
    }

    @Test
    void aFailureThatIsNotTheRaceIsNotRetriedTwice() {
        LocalDate from = LocalDate.of(2026, 11, 1);
        when(categoryRepository.findByUserIdOrderByDisplayNameAsc(USER)).thenReturn(List.of(category(3L)));
        when(budgetRepository.findInForce(USER, "EUR", from)).thenReturn(List.of());
        when(budgetRepository.findByUserIdAndCategoryIdAndCurrencyAndEffectiveFrom(USER, 3L, "EUR", from))
                .thenReturn(Optional.empty());
        when(budgetRepository.save(any())).thenThrow(new DataIntegrityViolationException("still failing"));

        assertThatThrownBy(() -> service().save(USER, 3L, "EUR", NOVEMBER, BigDecimal.TEN))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(budgetRepository, times(2)).save(any());
    }
}
