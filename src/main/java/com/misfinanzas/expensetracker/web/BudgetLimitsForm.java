package com.misfinanzas.expensetracker.web;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The Customize page's budgets form: one currency, the month the limits start in ({@code 2026-11}; empty
 * means the current month) and, per category id, the monthly limit as typed
 * ({@code limits[3]=150}). Values stay text so a rejected form can be shown back exactly as entered; an
 * empty value means no budget for that category. The currency must be three letters and each limit a positive
 * amount with at most two decimals.
 */
public class BudgetLimitsForm {

    private String currency;

    private String month;

    private Map<Long, String> limits = new LinkedHashMap<>();

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = normalizeCurrency(currency);
    }

    public String getMonth() {
        return month;
    }

    public void setMonth(String month) {
        this.month = month == null ? null : month.trim();
    }

    public Map<Long, String> getLimits() {
        return limits;
    }

    public void setLimits(Map<Long, String> limits) {
        this.limits = limits;
    }

    /** Trims and upper-cases a currency code, as binding does. */
    static String normalizeCurrency(String currency) {
        return currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
    }

    static boolean isValidCurrency(String currency) {
        return currency != null && currency.matches("[A-Z]{3}");
    }

    /** A positive amount with at most two decimals that fits the limit column. */
    static boolean isValidLimit(BigDecimal limit) {
        return limit != null && limit.signum() > 0 && limit.scale() <= 2 && limit.precision() - limit.scale() <= 17;
    }
}
