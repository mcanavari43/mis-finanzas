package com.misfinanzas.expensetracker.web;

import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The funnel events the page may report to the analytics tracker. They carry a name only, never data. A controller
 * flashes one after a real success; the next page renders it once as a {@code <meta name="analytics-event">} and
 * {@code app.js} sends it, so a refresh or a bookmarked url cannot fire it again.
 */
public enum AnalyticsEvent {

    ACCESS_REQUEST_SENT("access-request-sent"),
    REGISTRATION_COMPLETED("registration-completed"),
    FIRST_TRANSACTION_CREATED("first-transaction-created");

    /** The flash attribute (and so the model attribute of the next page) holding the event key. */
    public static final String FLASH_ATTRIBUTE = "analyticsEvent";

    private final String key;

    AnalyticsEvent(String key) {
        this.key = key;
    }

    /** The kebab-case name the tracker receives. */
    public String key() {
        return key;
    }

    /** Hands this event to the page the redirect lands on; it is consumed by that one request. */
    public void flash(RedirectAttributes redirect) {
        redirect.addFlashAttribute(FLASH_ATTRIBUTE, key);
    }
}
