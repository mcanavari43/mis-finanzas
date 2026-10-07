package com.misfinanzas.expensetracker.web;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * Form-backing bean for creating or updating a monthly category budget.
 * {@code currency} is trimmed and upper-cased on binding and must be three
 * letters (localized via {@code Pattern.currency}); the limit must be a
 * positive amount with at most two decimals.
 */
public class BudgetForm {

    @NotNull
    private Long categoryId;

    @NotNull
    @Pattern(regexp = "[A-Z]{3}")
    private String currency = "EUR";

    @NotNull
    @Positive
    @Digits(integer = 17, fraction = 2)
    private BigDecimal monthlyLimit;

    public Long getCategoryId() {
        return categoryId;
    }

    public void setCategoryId(Long categoryId) {
        this.categoryId = categoryId;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
    }

    public BigDecimal getMonthlyLimit() {
        return monthlyLimit;
    }

    public void setMonthlyLimit(BigDecimal monthlyLimit) {
        this.monthlyLimit = monthlyLimit;
    }
}
