package com.misfinanzas.expensetracker.domain;

/** Account role. ADMIN manages accounts; both roles own their own isolated financial data. */
public enum UserRole {
    USER,
    ADMIN
}
