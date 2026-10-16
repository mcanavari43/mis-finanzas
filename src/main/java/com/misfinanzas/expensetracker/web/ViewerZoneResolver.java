package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import java.time.DateTimeException;
import java.time.ZoneId;

/**
 * The time zone a page's dates are shown in: the viewer's own, as reported by their browser in the {@code tz}
 * cookie ({@code app.js} sets it from {@code Intl.DateTimeFormat().resolvedOptions().timeZone}), or the configured
 * default ({@code app.default-zone}, Europe/Rome) for a first visit, a browser without the script or a cookie that
 * is not a zone. The cookie is untrusted input: it is length-capped and parsed with {@link ZoneId#of}, and
 * anything that fails to parse falls back to the default, never to an error.
 */
public class ViewerZoneResolver {

    static final String COOKIE_NAME = "tz";
    /** The longest IANA zone id is well under this; anything longer is not worth parsing. */
    static final int MAX_LENGTH = 64;

    private final ZoneId defaultZone;

    public ViewerZoneResolver(ZoneId defaultZone) {
        this.defaultZone = defaultZone;
    }

    /** Fails fast, naming the property, when the configured default is not a time zone. */
    public static ViewerZoneResolver withDefault(String configuredZone) {
        try {
            return new ViewerZoneResolver(ZoneId.of(configuredZone == null ? "" : configuredZone.strip()));
        } catch (DateTimeException e) {
            throw new IllegalStateException("app.default-zone (APP_DEFAULT_ZONE) is not a valid time zone id, for "
                    + "example Europe/Rome");
        }
    }

    public ZoneId defaultZone() {
        return defaultZone;
    }

    public ZoneId resolve(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE_NAME.equals(cookie.getName())) {
                    return parse(cookie.getValue());
                }
            }
        }
        return defaultZone;
    }

    private ZoneId parse(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_LENGTH) {
            return defaultZone;
        }
        try {
            return ZoneId.of(value.strip());
        } catch (DateTimeException e) {
            return defaultZone;
        }
    }
}
