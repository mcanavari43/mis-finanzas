package com.misfinanzas.expensetracker.service;

import java.math.BigDecimal;

/**
 * An amount read from the request: a positive value of scale 2, the currency its text named (null when it named
 * none) and whether the text carried a bare {@code $}, which names no currency by itself (see
 * {@link IngestCurrency}).
 */
public record ParsedAmount(BigDecimal value, String currencyOrNull, boolean dollarAmbiguous) {
}
