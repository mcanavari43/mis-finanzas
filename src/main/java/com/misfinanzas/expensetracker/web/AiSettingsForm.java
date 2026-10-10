package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.AiProvider;
import jakarta.validation.constraints.NotNull;

/**
 * Form-backing bean for the AI settings. {@code apiKey} is write-only: it is
 * never rendered back, and it is excluded from {@link #toString()} so it cannot
 * reach a log line through a binding result or a debug print.
 */
public class AiSettingsForm {

    @NotNull
    private AiProvider provider;

    private String apiKey;

    public AiProvider getProvider() {
        return provider;
    }

    public void setProvider(AiProvider provider) {
        this.provider = provider;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    @Override
    public String toString() {
        return "AiSettingsForm{provider=" + provider + "}";
    }
}
