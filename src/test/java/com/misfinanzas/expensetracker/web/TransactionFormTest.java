package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionFormTest {

    @Test
    void fromTransaction_copiesAllFieldsForEditing() {
        Category category = new Category("Supermercado", "supermercado");
        Transaction transaction = new Transaction(TransactionType.EXPENSE, new BigDecimal("42.50"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", category);

        TransactionForm form = TransactionForm.fromTransaction(transaction);

        assertThat(form.getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(form.getAmount()).isEqualByComparingTo("42.50");
        assertThat(form.getCurrency()).isEqualTo("EUR");
        assertThat(form.getDate()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(form.getConcept()).isEqualTo("Mercadona");
        assertThat(form.getCategory()).isEqualTo("Supermercado");
    }

    @Test
    void fromTransaction_leavesCategoryNull_forIncome() {
        Transaction transaction = new Transaction(TransactionType.INCOME, new BigDecimal("1500.00"),
                "EUR", LocalDate.of(2026, 6, 1), "Salary", null);

        TransactionForm form = TransactionForm.fromTransaction(transaction);

        assertThat(form.getType()).isEqualTo(TransactionType.INCOME);
        assertThat(form.getCategory()).isNull();
    }
}
