package com.misfinanzas.expensetracker.web;

/**
 * Form-backing bean for the default currency on the settings page. An empty {@code currency} is the
 * "automatic" option; anything else must be one of the offered codes, which the service checks.
 */
public class DefaultCurrencyForm {

    private String currency;

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }
}
