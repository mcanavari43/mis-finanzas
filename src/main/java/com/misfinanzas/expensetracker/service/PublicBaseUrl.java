package com.misfinanzas.expensetracker.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * The public address of this instance ({@code app.public-base-url}), validated once at startup. Invitation and
 * reset links are built from it, never from the request's Host header, so a forged Host cannot point a link at
 * another site. Shared by the admin panel and the "forgot password" email.
 */
public final class PublicBaseUrl {

    private final String value;
    private final String host;

    private PublicBaseUrl(String value, String host) {
        this.value = value;
        this.host = host;
    }

    /**
     * An absolute URL without credentials, query or fragment; a trailing slash is dropped. It must be
     * https, except that plain http is tolerated for a loopback host (a local run) unless
     * {@code requireHttps} (the prod profile). The value is never echoed in a message.
     */
    public static PublicBaseUrl of(String configured, boolean requireHttps) {
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("app.public-base-url (APP_PUBLIC_BASE_URL) is not set. The admin panel "
                    + "builds invitation and reset links from the public address of this instance, for example "
                    + "APP_PUBLIC_BASE_URL=https://finanzas.example.org in the instance's .env file "
                    + "(see deploy/README.md, section 13.11). For a local run use http://localhost:<port>.");
        }
        String message = "app.public-base-url must be an absolute http or https URL (for example "
                + "https://finanzas.example.org) without credentials, query or fragment";
        URI uri;
        try {
            uri = new URI(configured.strip());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(message);
        }
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        boolean http = "http".equalsIgnoreCase(uri.getScheme());
        if (!(https || http) || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalStateException(message);
        }
        if (!https && (requireHttps || !isLoopback(uri.getHost()))) {
            throw new IllegalStateException("app.public-base-url must use https: plain http is accepted only for "
                    + "localhost, and not at all under the prod profile (see deploy/README.md, section 13.11)");
        }
        String normalized = uri.toString();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return new PublicBaseUrl(normalized, uri.getAuthority());
    }

    /** {@code <base><path>}, for a page or an asset of this instance (the logo of an email, for example). */
    public String absolute(String path) {
        return value + path;
    }

    /** The public host (with its port when the address has one), as shown in the footer of an email. */
    public String host() {
        return host;
    }

    /** {@code <base><path>?token=<rawToken>}: the only place that shape is built. */
    public String link(String path, String rawToken) {
        return value + path + "?token=" + rawToken;
    }

    /** localhost, 127.x.x.x or [::1] only: a name that merely starts like one (localhost.evil.com) is not. */
    private static boolean isLoopback(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals("localhost") || name.equals("[::1]") || name.matches("127(\\.\\d{1,3}){3}");
    }
}
