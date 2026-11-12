package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;

class AnalyticsEventTest {

    @Test
    void theKeysAreTheKebabCaseNamesTheTrackerReceives() {
        assertThat(AnalyticsEvent.ACCESS_REQUEST_SENT.key()).isEqualTo("access-request-sent");
        assertThat(AnalyticsEvent.REGISTRATION_COMPLETED.key()).isEqualTo("registration-completed");
        assertThat(AnalyticsEvent.FIRST_TRANSACTION_CREATED.key()).isEqualTo("first-transaction-created");
    }

    @Test
    void flashingStoresOnlyTheKeyUnderTheNameTheLayoutReads() {
        RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();

        AnalyticsEvent.REGISTRATION_COMPLETED.flash(redirect);

        assertThat(redirect.getFlashAttributes()).hasSize(1);
        assertThat(redirect.getFlashAttributes().get(AnalyticsEvent.FLASH_ATTRIBUTE))
                .isEqualTo("registration-completed");
        assertThat(redirect).isEmpty();
    }
}
