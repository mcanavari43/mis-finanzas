package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * The repositories' unscoped {@code save} and {@code delete(entity)} are only
 * safe because the service loads the entity through a userId-scoped lookup
 * first. These tests pin that order: lookup with the caller's id, then write.
 */
@ExtendWith(MockitoExtension.class)
class BudgetServiceScopingTest {

    private static final long USER = 7L;

    @Mock
    private CategoryBudgetRepository budgetRepository;

    @Mock
    private CategoryRepository categoryRepository;

    @Test
    void updateLimit_loadsTheBudgetByIdAndUserBeforeSaving() {
        CategoryBudget budget = new CategoryBudget(USER, new Category(USER, "Ocio", "ocio"), "EUR", BigDecimal.TEN);
        when(budgetRepository.findByIdAndUserId(4L, USER)).thenReturn(Optional.of(budget));
        when(budgetRepository.save(budget)).thenReturn(budget);

        new BudgetService(budgetRepository, categoryRepository).updateLimit(USER, 4L, BigDecimal.ONE);

        InOrder order = inOrder(budgetRepository);
        order.verify(budgetRepository).findByIdAndUserId(4L, USER);
        order.verify(budgetRepository).save(budget);
        verifyNoMoreInteractions(budgetRepository);
    }

    @Test
    void delete_loadsTheBudgetByIdAndUserBeforeDeletingThatEntity() {
        CategoryBudget budget = new CategoryBudget(USER, new Category(USER, "Ocio", "ocio"), "EUR", BigDecimal.TEN);
        when(budgetRepository.findByIdAndUserId(4L, USER)).thenReturn(Optional.of(budget));

        new BudgetService(budgetRepository, categoryRepository).delete(USER, 4L);

        InOrder order = inOrder(budgetRepository);
        order.verify(budgetRepository).findByIdAndUserId(4L, USER);
        order.verify(budgetRepository).delete(budget);
        verifyNoMoreInteractions(budgetRepository);
    }

    @Test
    void aMissedLookupNeverReachesSaveOrDelete() {
        when(budgetRepository.findByIdAndUserId(9L, USER)).thenReturn(Optional.empty());
        BudgetService service = new BudgetService(budgetRepository, categoryRepository);

        assertThatThrownBy(() -> service.updateLimit(USER, 9L, BigDecimal.ONE))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.delete(USER, 9L)).isInstanceOf(NoSuchElementException.class);

        verify(budgetRepository, never()).save(any());
        verify(budgetRepository, never()).delete(any());
    }

    @Test
    void save_resolvesTheCategoryAndTheExistingBudgetWithTheCallersId() {
        Category category = new Category(USER, "Ocio", "ocio");
        when(categoryRepository.findByIdAndUserId(3L, USER)).thenReturn(Optional.of(category));
        when(budgetRepository.findByUserIdAndCategoryIdAndCurrency(USER, 3L, "EUR")).thenReturn(Optional.empty());
        when(budgetRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        new BudgetService(budgetRepository, categoryRepository).save(USER, 3L, "EUR", BigDecimal.TEN);

        verify(categoryRepository).findByIdAndUserId(3L, USER);
        verify(budgetRepository).findByUserIdAndCategoryIdAndCurrency(USER, 3L, "EUR");
    }
}
