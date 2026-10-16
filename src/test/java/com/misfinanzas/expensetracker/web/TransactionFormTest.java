package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionFormTest {

    @Test
    void fromTransaction_copiesAllFieldsForEditing() {
        Category category = new Category(1L, "Supermercado", "supermercado");
        Transaction transaction = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("42.50"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", category);

        org.springframework.test.util.ReflectionTestUtils.setField(category, "id", 9L);

        TransactionForm form = TransactionForm.fromTransaction(transaction);

        assertThat(form.getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(form.getAmount()).isEqualByComparingTo("42.50");
        assertThat(form.getCurrency()).isEqualTo("EUR");
        assertThat(form.getDate()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(form.getConcept()).isEqualTo("Mercadona");
        assertThat(form.getCategoryId()).isEqualTo(9L);
        assertThat(form.getNewCategory()).isNull();
    }

    @Test
    void fromTransaction_leavesCategoryNull_forIncome() {
        Transaction transaction = new Transaction(1L, TransactionType.INCOME, new BigDecimal("1500.00"),
                "EUR", LocalDate.of(2026, 6, 1), "Salary", null);

        TransactionForm form = TransactionForm.fromTransaction(transaction);

        assertThat(form.getType()).isEqualTo(TransactionType.INCOME);
        assertThat(form.getCategoryId()).isNull();
    }

    @Test
    void setCurrency_trimsAndUppercases() {
        TransactionForm form = new TransactionForm();

        form.setCurrency("  usd ");

        assertThat(form.getCurrency()).isEqualTo("USD");
    }

    @Test
    void currency_mustBeExactlyThreeLetters() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            for (String invalid : new String[] {"EURO", "EU", "", "E1R", "€"}) {
                TransactionForm form = validForm();
                form.setCurrency(invalid);
                assertThat(validator.validateProperty(form, "currency"))
                        .as("currency '%s' must be rejected", invalid)
                        .isNotEmpty();
            }
            TransactionForm form = validForm();
            form.setCurrency("gbp");
            assertThat(validator.validateProperty(form, "currency")).isEmpty();
        }
    }

    @Test
    void description_isOptional_butCappedAtTheColumnLength() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            for (String optional : new String[] {null, "", "   "}) {
                TransactionForm form = validForm();
                form.setConcept(optional);
                assertThat(validator.validate(form)).as("description '%s' must be accepted", optional).isEmpty();
            }
            TransactionForm form = validForm();
            form.setConcept("x".repeat(256));
            assertThat(validator.validateProperty(form, "concept")).isNotEmpty();
        }
    }

    private static TransactionForm validForm() {
        TransactionForm form = new TransactionForm();
        form.setAmount(new BigDecimal("1.00"));
        form.setDate(LocalDate.of(2026, 6, 1));
        form.setConcept("Test");
        return form;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"null", "NULL", " Null "})
    void newCategoryNamedNull_isNotANewCategory(String name) {
        TransactionForm form = new TransactionForm();
        form.setNewCategory(name);

        assertThat(form.hasNewCategory()).isFalse();
        assertThat(form.getNewCategory()).isEmpty();
    }

    @Test
    void conceptMissingNotice_showsOnlyWhileTheDescriptionIsStillEmpty() {
        TransactionForm form = new TransactionForm();
        assertThat(form.showConceptMissingNotice()).isFalse();

        form.setConceptMissing(true);
        assertThat(form.showConceptMissingNotice()).isTrue();

        form.setConcept("Mercadona");
        assertThat(form.showConceptMissingNotice()).isFalse();
    }
}
