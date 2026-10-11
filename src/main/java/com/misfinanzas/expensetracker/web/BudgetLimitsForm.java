package com.misfinanzas.expensetracker.web;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The Customize page's budgets form: one currency and, per category id, the monthly limit as typed
 * ({@code limits[3]=150}). Values stay text so a rejected form can be shown back exactly as entered; an
 * empty value means no budget for that category.
 */
public class BudgetLimitsForm {

    private String currency;

    private Map<Long, String> limits = new LinkedHashMap<>();

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = BudgetForm.normalizeCurrency(currency);
    }

    public Map<Long, String> getLimits() {
        return limits;
    }

    public void setLimits(Map<Long, String> limits) {
        this.limits = limits;
    }
}
