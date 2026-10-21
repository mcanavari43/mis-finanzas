package com.misfinanzas.expensetracker.domain;

/**
 * What a {@link TransactionSeries} represents. Only INSTALLMENT exists today (an expense paid in monthly
 * installments); a recurring kind can be added later (the schema CHECK in V14 must be widened with it).
 */
public enum SeriesKind {
    INSTALLMENT
}
