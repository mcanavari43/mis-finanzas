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
import java.util.HashMap;
import java.util.Map;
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

    @Test
    void saveMonthlyLimits_setsUpdatesAndRemovesTheBudgetsOfOneCurrency() {
        Category ropa = categoryRepository.save(new Category(userId, "Ropa", "ropa"));
        Category casa = categoryRepository.save(new Category(userId, "Casa", "casa"));
        service.save(userId, ropa.getId(), "EUR", new BigDecimal("50"));
        service.save(userId, casa.getId(), "EUR", new BigDecimal("70"));
        service.save(userId, ropa.getId(), "USD", new BigDecimal("40"));

        Map<Long, BigDecimal> limits = new HashMap<>();
        limits.put(ocio.getId(), new BigDecimal("120.5")); // new
        limits.put(ropa.getId(), null);                    // empty: no budget any more
        limits.put(casa.getId(), new BigDecimal("90"));    // changed
        service.saveMonthlyLimits(userId, "EUR", limits);

        assertThat(service.findByCurrency(userId, "EUR"))
                .extracting(b -> b.getCategory().getDisplayName(), CategoryBudget::getMonthlyLimit)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("Ocio", new BigDecimal("120.50")),
                        org.assertj.core.groups.Tuple.tuple("Casa", new BigDecimal("90.00")));
        assertThat(service.findByCurrency(userId, "USD")).as("other currencies are untouched").hasSize(1);
    }

    @Test
    void saveMonthlyLimits_withAnotherUsersCategoryChangesNothing() {
        Category theirs = categoryRepository.save(new Category(otherUserId, "Suyo", "suyo"));
        Map<Long, BigDecimal> limits = new HashMap<>();
        limits.put(ocio.getId(), new BigDecimal("10"));
        limits.put(theirs.getId(), new BigDecimal("10"));

        assertThatThrownBy(() -> service.saveMonthlyLimits(userId, "EUR", limits))
                .isInstanceOf(NoSuchElementException.class);
        assertThat(service.findAll(userId)).as("checked before anything is written").isEmpty();
        assertThat(service.findAll(otherUserId)).isEmpty();
    }
}
