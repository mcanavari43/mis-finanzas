package com.misfinanzas.expensetracker.service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The mutable fields shared by {@link TransactionService#save} and
 * {@link TransactionService#edit}, grouped into a single record so a caller
 * cannot accidentally swap two adjacent {@code String} parameters
 * ({@code concept} and {@code newCategoryName}) with no compiler protection.
 *
 * <p>An expense names its category in one of two ways: {@code categoryId}, one
 * of the user's existing categories, or {@code newCategoryName}, a name that is
 * resolved through {@link CategoryNormalizer} (reusing a near-duplicate or
 * creating it). A non-blank new name wins over the id.
 *
 * <p>The description ({@code concept}) is optional: it is trimmed, and a
 * missing one becomes an empty string, never null (the column is NOT NULL).
 * The literal text "null" (any case) is a stringified missing value, so it is
 * stored as empty too.
 */
public record TransactionCommand(BigDecimal amount, String currency, LocalDate date,
                                  String concept, Long categoryId, String newCategoryName) {

    public TransactionCommand {
        concept = concept == null || concept.isBlank() || "null".equalsIgnoreCase(concept.trim())
                ? "" : concept.trim();
    }

    /** A command that names its category only by name (e.g. the demo seeder). */
    public TransactionCommand(BigDecimal amount, String currency, LocalDate date, String concept,
                              String categoryName) {
        this(amount, currency, date, concept, null, categoryName);
    }
}
