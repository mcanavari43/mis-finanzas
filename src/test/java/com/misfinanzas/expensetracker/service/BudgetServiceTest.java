package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.math.BigDecimal;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
class BudgetServiceTest {

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    private BudgetService service;
    private Category ocio;

    @BeforeEach
    void setUp() {
        service = new BudgetService(budgetRepository, categoryRepository);
        ocio = categoryRepository.save(new Category("Ocio", "ocio"));
    }

    @Test
    void save_createsThenUpdatesTheSameCategoryCurrencyPair() {
        CategoryBudget created = service.save(ocio.getId(), "EUR", new BigDecimal("150"));
        CategoryBudget updated = service.save(ocio.getId(), "EUR", new BigDecimal("175.5"));
        service.save(ocio.getId(), "USD", new BigDecimal("100"));

        assertThat(updated.getId()).isEqualTo(created.getId());
        assertThat(service.findAll()).hasSize(2);
        assertThat(budgetRepository.findByCategoryIdAndCurrency(ocio.getId(), "EUR"))
                .get().extracting(CategoryBudget::getMonthlyLimit).isEqualTo(new BigDecimal("175.50"));
        assertThat(service.findByCurrency("USD")).extracting(CategoryBudget::getCurrency).containsExactly("USD");
    }

    @Test
    void updateLimitAndDelete_workById_andRejectUnknownIds() {
        CategoryBudget budget = service.save(ocio.getId(), "EUR", new BigDecimal("150"));

        service.updateLimit(budget.getId(), new BigDecimal("80"));
        assertThat(budgetRepository.findById(budget.getId())).get()
                .extracting(CategoryBudget::getMonthlyLimit).isEqualTo(new BigDecimal("80.00"));

        service.delete(budget.getId());
        assertThat(budgetRepository.findAll()).isEmpty();

        assertThatThrownBy(() -> service.delete(budget.getId())).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.save(999L, "EUR", BigDecimal.TEN)).isInstanceOf(NoSuchElementException.class);
    }
}
