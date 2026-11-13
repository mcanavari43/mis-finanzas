package com.misfinanzas.expensetracker.web;

/**
 * What the page head needs to render the analytics script: all of it is already validated.
 *
 * @param keepCampaignQuery true only on the allowlisted public landing pages: the tracker may then see the query
 *                          string (app.js keeps just the utm_* keys). Everywhere else the tracker is told to exclude
 *                          the query string itself, so a token url is protected even when app.js fails to load.
 */
public record AnalyticsTag(boolean enabled, String scriptUrl, String websiteId, String domains,
                           boolean keepCampaignQuery) {

    /** No tracker: nothing is rendered. */
    public static final AnalyticsTag OFF = new AnalyticsTag(false, "", "", "", false);

    /** The same tracker, allowed to report the campaign query of the page. */
    public AnalyticsTag withCampaignQuery() {
        return new AnalyticsTag(enabled, scriptUrl, websiteId, domains, true);
    }
}
