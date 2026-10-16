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
 * The literal text "null" (any case, trimmed) is a stringified missing value,
 * so it is stored as empty too, and as a new category name it counts as blank.
 */
public record TransactionCommand(BigDecimal amount, String currency, LocalDate date,
                                  String concept, Long categoryId, String newCategoryName) {

    public TransactionCommand {
        concept = concept == null || isLiteralNull(concept) ? "" : concept.trim();
        if (isLiteralNull(newCategoryName)) {
            newCategoryName = "";
        }
    }

    /** True for the text "null" in any case, trimmed: a stringified missing value, never a real name. */
    public static boolean isLiteralNull(String value) {
        return value != null && "null".equalsIgnoreCase(value.trim());
    }

    /** A command that names its category only by name (e.g. the demo seeder). */
    public TransactionCommand(BigDecimal amount, String currency, LocalDate date, String concept,
                              String categoryName) {
        this(amount, currency, date, concept, null, categoryName);
    }
}
