package com.misfinanzas.expensetracker.domain;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class AuditActionTest {

    @Test
    void aResetRequestedOrEmailedByTheVisitorIsNotAnAdminAction() {
        assertThat(AuditAction.RESET_REQUESTED.byAdmin()).isFalse();
        assertThat(AuditAction.RESET_EMAIL_SENT.byAdmin()).isFalse();
    }

    @Test
    void everyActionHasATitleInEveryLanguageForTheActivityList() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasenames("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setUseCodeAsDefaultMessage(false);
        messages.setFallbackToSystemLocale(false);
        for (AuditAction action : AuditAction.values()) {
            for (String language : new String[] {"es", "it"}) {
                assertThat(messages.getMessage("admin.activity.action." + action.name(), null,
                        Locale.forLanguageTag(language))).as(action + " in " + language).isNotBlank();
            }
        }
    }
}
