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
        this.currency = normalizeCurrency(currency);
    }

    /** Trims and upper-cases a currency code, as binding does. */
    static String normalizeCurrency(String currency) {
        return currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
    }

    /** True for a three-letter code, the rule {@link #getCurrency()} is validated against. */
    static boolean isValidCurrency(String currency) {
        return currency != null && currency.matches("[A-Z]{3}");
    }

    /** True for a positive amount with at most two decimals, the rule {@link #getMonthlyLimit()} is validated against. */
    static boolean isValidLimit(BigDecimal limit) {
        return limit != null && limit.signum() > 0 && limit.scale() <= 2 && limit.precision() - limit.scale() <= 17;
    }

    public BigDecimal getMonthlyLimit() {
        return monthlyLimit;
    }

    public void setMonthlyLimit(BigDecimal monthlyLimit) {
        this.monthlyLimit = monthlyLimit;
    }
}
