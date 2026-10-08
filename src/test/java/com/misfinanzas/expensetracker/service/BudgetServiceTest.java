package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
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

    @Autowired
    private UserRepository userRepository;

    private BudgetService service;
    private long userId;
    private long otherUserId;
    private Category ocio;

    @BeforeEach
    void setUp() {
        service = new BudgetService(budgetRepository, categoryRepository);
        userId = Owners.create(userRepository, "a@example.com");
        otherUserId = Owners.create(userRepository, "b@example.com");
        ocio = categoryRepository.save(new Category(userId, "Ocio", "ocio"));
    }

    @Test
    void save_createsThenUpdatesTheSameCategoryCurrencyPair() {
        CategoryBudget created = service.save(userId, ocio.getId(), "EUR", new BigDecimal("150"));
        CategoryBudget updated = service.save(userId, ocio.getId(), "EUR", new BigDecimal("175.5"));
        service.save(userId, ocio.getId(), "USD", new BigDecimal("100"));

        assertThat(updated.getId()).isEqualTo(created.getId());
        assertThat(service.findAll(userId)).hasSize(2);
        assertThat(budgetRepository.findByUserIdAndCategoryIdAndCurrency(userId, ocio.getId(), "EUR"))
                .get().extracting(CategoryBudget::getMonthlyLimit).isEqualTo(new BigDecimal("175.50"));
        assertThat(service.findByCurrency(userId, "USD")).extracting(CategoryBudget::getCurrency).containsExactly("USD");
    }

    @Test
    void updateLimitAndDelete_workById_andRejectUnknownIds() {
        CategoryBudget budget = service.save(userId, ocio.getId(), "EUR", new BigDecimal("150"));

        service.updateLimit(userId, budget.getId(), new BigDecimal("80"));
        assertThat(budgetRepository.findByIdAndUserId(budget.getId(), userId)).get()
                .extracting(CategoryBudget::getMonthlyLimit).isEqualTo(new BigDecimal("80.00"));

        service.delete(userId, budget.getId());
        assertThat(service.findAll(userId)).isEmpty();

        assertThatThrownBy(() -> service.delete(userId, budget.getId())).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.save(userId, 999L, "EUR", BigDecimal.TEN)).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void anotherUsersBudgetsAndCategoriesAreNotFound() {
        CategoryBudget mine = service.save(userId, ocio.getId(), "EUR", new BigDecimal("150"));

        assertThatThrownBy(() -> service.save(otherUserId, ocio.getId(), "EUR", BigDecimal.TEN))
                .isInstanceOf(NoSuchElementException.class); // B cannot budget A's category
        assertThatThrownBy(() -> service.updateLimit(otherUserId, mine.getId(), BigDecimal.ONE))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.delete(otherUserId, mine.getId()))
                .isInstanceOf(NoSuchElementException.class);

        assertThat(service.findAll(otherUserId)).isEmpty();
        assertThat(service.findByCurrency(otherUserId, "EUR")).isEmpty();
        assertThat(service.categories(otherUserId)).isEmpty();
        assertThat(service.findAll(userId)).singleElement()
                .satisfies(kept -> assertThat(kept.getMonthlyLimit()).isEqualByComparingTo("150.00"));
        assertThat(service.categories(userId)).extracting(Category::getDisplayName).containsExactly("Ocio");
    }
}
