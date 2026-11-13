package com.misfinanzas.expensetracker.web;

import java.util.regex.Pattern;

/**
 * The self-hosted analytics endpoint ({@code app.analytics.host} and {@code app.analytics.website-id}), validated
 * once at startup. Both blank means disabled; exactly one set is a configuration error. The host ends up inside the
 * Content-Security-Policy header, so only a bare https origin made of {@code [a-z0-9.-]} and an optional port is
 * accepted: nothing that could add a directive or a source. Values are never echoed in a message.
 */
public final class AnalyticsSettings {

    private static final Pattern ORIGIN = Pattern.compile("https://[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:[0-9]{1,5})?");
    private static final Pattern UUID = Pattern
            .compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final AnalyticsSettings DISABLED = new AnalyticsSettings(null, null, AnalyticsTag.OFF);

    private final String origin;
    private final String websiteId;
    private final AnalyticsTag tag;
    private final AnalyticsTag campaignTag;

    private AnalyticsSettings(String origin, String websiteId, AnalyticsTag tag) {
        this.origin = origin;
        this.websiteId = websiteId;
        this.tag = tag;
        this.campaignTag = tag.enabled() ? tag.withCampaignQuery() : tag;
    }

    public static AnalyticsSettings disabled() {
        return DISABLED;
    }

    /**
     * @param publicHost the public host of this instance (a port is dropped): the only domain the tracker may
     *                   report from
     */
    public static AnalyticsSettings of(String host, String websiteId, String publicHost) {
        boolean noHost = host == null || host.isBlank();
        boolean noId = websiteId == null || websiteId.isBlank();
        if (noHost && noId) {
            return DISABLED;
        }
        if (noHost || noId) {
            throw new IllegalStateException("app.analytics.host (APP_ANALYTICS_HOST) and app.analytics.website-id "
                    + "(APP_ANALYTICS_WEBSITE_ID) must be set together, or both left empty to disable analytics");
        }
        String origin = host.strip();
        if (origin.endsWith("/")) {
            origin = origin.substring(0, origin.length() - 1);
        }
        if (!ORIGIN.matcher(origin).matches()) {
            throw new IllegalStateException("app.analytics.host must be an https origin with a lowercase host and "
                    + "an optional port (for example https://umami.example.com), without credentials, path, "
                    + "query or fragment");
        }
        String id = websiteId.strip();
        if (!UUID.matcher(id).matches()) {
            throw new IllegalStateException("app.analytics.website-id must be a UUID");
        }
        String domain = publicHost.strip();
        int colon = domain.indexOf(':');
        if (colon >= 0) {
            domain = domain.substring(0, colon);
        }
        return new AnalyticsSettings(origin, id, new AnalyticsTag(true, origin + "/script.js", id, domain, false));
    }

    public boolean enabled() {
        return origin != null;
    }

    /** The validated {@code https://host[:port]}, safe to put in a CSP source list. Only when enabled. */
    public String origin() {
        return origin;
    }

    /** The default tracker: it excludes the url query string. */
    public AnalyticsTag tag() {
        return tag;
    }

    /** The tracker for the allowlisted landing pages: it reports the query string (app.js keeps only utm_*). */
    public AnalyticsTag campaignTag() {
        return campaignTag;
    }
}
