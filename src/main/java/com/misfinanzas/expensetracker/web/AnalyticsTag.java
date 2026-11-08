package com.misfinanzas.expensetracker.web;

/** What the page head needs to render the analytics script: all of it is already validated. */
public record AnalyticsTag(boolean enabled, String scriptUrl, String websiteId, String domains) {

    /** No tracker: nothing is rendered. */
    public static final AnalyticsTag OFF = new AnalyticsTag(false, "", "", "");
}
