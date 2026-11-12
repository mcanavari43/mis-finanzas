package com.misfinanzas.expensetracker.service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What an ingest request ended with: the expense's id and stored values, and whether this request created it
 * ({@code created}) or found it already there (a repeated idempotency key, or the same expense within the window).
 */
public record IngestResult(long id, boolean created, BigDecimal amount, String currency, LocalDate date) {
}
