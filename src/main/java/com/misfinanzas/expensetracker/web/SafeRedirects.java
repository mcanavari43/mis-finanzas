package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Same-origin redirect validation shared by the locale and tone switches
 * (CWE-601: open redirect via client-controlled targets such as the
 * {@code Referer} header or a {@code returnTo} field).
 *
 * <p>An absolute URL is accepted when its scheme is http(s), it carries no
 * user info, and its host and port match the current request; only its path
 * and query are kept, so the redirect stays relative. A bare relative path
 * starting with a single {@code /} is also accepted; {@code //host} is
 * protocol-relative and browsers normalize backslashes to slashes
 * ({@code /\host}), so both are rejected, as are control characters.
 */
final class SafeRedirects {

    private static final String[] TOKEN_PAGES = {"/register", "/reset"};

    private SafeRedirects() {
    }

    /** The safe relative target, or {@code null} when it must not be followed. */
    static String toSameOriginPath(String target, HttpServletRequest request) {
        if (target == null || target.isEmpty() || target.indexOf('\\') >= 0
                || target.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            return null;
        }
        if (target.startsWith("/")) {
            return isSafeRelativePath(target) ? withoutSecretQuery(target) : null;
        }
        URI uri;
        try {
            uri = new URI(target);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                || uri.getRawUserInfo() != null || uri.getHost() == null
                || !uri.getHost().equalsIgnoreCase(request.getServerName())
                || effectivePort(uri) != request.getServerPort()) {
            return null;
        }
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        String relative = uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
        return isSafeRelativePath(relative) ? withoutSecretQuery(relative) : null;
    }

    /**
     * Pages whose query string carries a single-use token (invitation and reset
     * links) are redirected to without it, so a language switch cannot copy the
     * token into a Location header, a log line or the next Referer.
     */
    private static String withoutSecretQuery(String path) {
        int query = path.indexOf('?');
        if (query < 0) {
            return path;
        }
        String base = path.substring(0, query);
        for (String secret : TOKEN_PAGES) {
            if (base.equals(secret) || base.startsWith(secret + "/")) {
                return base;
            }
        }
        return path;
    }

    private static boolean isSafeRelativePath(String path) {
        return path.startsWith("/") && !path.startsWith("//");
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return uri.getScheme().equalsIgnoreCase("https") ? 443 : 80;
    }
}
