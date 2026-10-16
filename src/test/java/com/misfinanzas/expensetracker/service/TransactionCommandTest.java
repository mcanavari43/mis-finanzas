package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionCommandTest {

    private static TransactionCommand withConcept(String concept) {
        return new TransactionCommand(new BigDecimal("1.00"), "EUR", LocalDate.of(2026, 6, 10), concept, 1L, null);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "null", "NULL", " Null "})
    void missingOrLiteralNullConcept_isStoredAsEmpty(String concept) {
        assertThat(withConcept(concept).concept()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Mercadona", " Mercadona ", "Nullarbor"})
    void realConcept_isTrimmedAndKept(String concept) {
        assertThat(withConcept(concept).concept()).isEqualTo(concept.trim());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "NULL", " Null "})
    void literalNullNewCategory_isTreatedAsBlank(String name) {
        TransactionCommand command = new TransactionCommand(new BigDecimal("1.00"), "EUR",
                LocalDate.of(2026, 6, 10), "Mercadona", 1L, name);

        assertThat(command.newCategoryName()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Farmacia", "Nullarbor"})
    void realNewCategory_isKept(String name) {
        TransactionCommand command = new TransactionCommand(new BigDecimal("1.00"), "EUR",
                LocalDate.of(2026, 6, 10), "Mercadona", 1L, name);

        assertThat(command.newCategoryName()).isEqualTo(name);
    }
}
