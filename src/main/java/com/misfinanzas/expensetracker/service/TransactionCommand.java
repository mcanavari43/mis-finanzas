package com.misfinanzas.expensetracker.service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The mutable fields shared by {@link TransactionService#save} and
 * {@link TransactionService#edit}, grouped into a single record so a caller
 * cannot accidentally swap two adjacent {@code String} parameters
 * ({@code concept} and {@code categoryName}) with no compiler protection.
 */
public record TransactionCommand(BigDecimal amount, String currency, LocalDate date,
                                  String concept, String categoryName) {
}
