package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Budgets are read and written per user; the same category and currency may be budgeted by each user. */
@DataJpaTest
class CategoryBudgetRepositoryTest {

    @Autowired
    private CategoryBudgetRepository budgets;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private UserRepository users;

    private long userId;
    private long otherUserId;
    private Category mine;
    private Category theirs;

    @BeforeEach
    void createTwoOwnersWithACategoryEach() {
        userId = Owners.create(users, "a@example.com");
        otherUserId = Owners.create(users, "b@example.com");
        mine = categories.save(new Category(userId, "Ocio", "ocio"));
        theirs = categories.save(new Category(otherUserId, "Ocio", "ocio"));
    }

    private CategoryBudget budget(long owner, Category category, String currency, String limit) {
        return budgets.save(new CategoryBudget(owner, category, currency, new BigDecimal(limit)));
    }

    @Test
    void queriesReturnOnlyTheCallersBudgets() {
        budget(userId, mine, "EUR", "100.00");
        budget(userId, mine, "USD", "50.00");
        budget(otherUserId, theirs, "EUR", "999.00");

        assertThat(budgets.findAllOrdered(userId)).extracting(CategoryBudget::getCurrency)
                .containsExactly("EUR", "USD");
        assertThat(budgets.findByUserIdAndCurrency(userId, "EUR")).singleElement()
                .satisfies(found -> assertThat(found.getMonthlyLimit()).isEqualByComparingTo("100.00"));
        assertThat(budgets.findByUserIdAndCategoryIdAndCurrency(userId, mine.getId(), "USD")).isPresent();
        assertThat(budgets.findByUserIdAndCategoryIdAndCurrency(userId, theirs.getId(), "EUR")).isEmpty();
        assertThat(budgets.findAllOrdered(otherUserId)).singleElement()
                .satisfies(found -> assertThat(found.getMonthlyLimit()).isEqualByComparingTo("999.00"));
    }

    @Test
    void findByIdAndUserIdDoesNotRevealAnotherUsersBudget() {
        Long theirBudgetId = budget(otherUserId, theirs, "EUR", "999.00").getId();

        assertThat(budgets.findByIdAndUserId(theirBudgetId, userId)).isEmpty();
        assertThat(budgets.findByIdAndUserId(theirBudgetId, otherUserId)).isPresent();
    }

    @Test
    void deleteAllByUserIdOnlyTouchesThatUser() {
        budget(userId, mine, "EUR", "1.00");
        budget(otherUserId, theirs, "EUR", "2.00");

        assertThat(budgets.deleteAllByUserId(userId)).isEqualTo(1);

        assertThat(budgets.findAllOrdered(userId)).isEmpty();
        assertThat(budgets.findAllOrdered(otherUserId)).hasSize(1);
    }

    @Test
    void aBudgetCannotPointAtAnotherUsersCategory() {
        assertThatThrownBy(() -> budgets.save(new CategoryBudget(userId, theirs, "EUR", BigDecimal.TEN)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
