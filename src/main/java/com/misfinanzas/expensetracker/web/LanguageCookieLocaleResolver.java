package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.servlet.LocaleResolver;

import java.time.Duration;
import java.util.Locale;

/**
 * Picks the UI language (spec: "Multi-Locale UI"). The app speaks exactly
 * Spanish and Italian:
 * <ol>
 *   <li>a choice made with the ES/IT switch ({@code POST /locale/{lang}} or
 *       {@code ?lang=}) is kept in the {@code lang} cookie and wins;</li>
 *   <li>otherwise the browser's {@code Accept-Language}: the first supported
 *       language in the client's preference order (q-values included), so
 *       any {@code it} preference before a Spanish one means Italian;</li>
 *   <li>otherwise Spanish.</li>
 * </ol>
 * The cookie only ever holds {@code es} or {@code it}; any other value is
 * ignored. It is a technical preference cookie (HttpOnly, SameSite=Lax, Secure
 * on secure requests, one year, path /), like the {@code tone} cookie.
 */
public class LanguageCookieLocaleResolver implements LocaleResolver {

    public static final String COOKIE_NAME = "lang";
    static final Duration MAX_AGE = Duration.ofDays(365);

    private static final Locale SPANISH = Locale.forLanguageTag("es");
    private static final Locale ITALIAN = Locale.forLanguageTag("it");
    private static final Locale DEFAULT = SPANISH;

    /** Set during the request that changed the language, so the rest of it renders in the new one. */
    private static final String CHOSEN_ATTRIBUTE = LanguageCookieLocaleResolver.class.getName() + ".CHOSEN";

    @Override
    public Locale resolveLocale(HttpServletRequest request) {
        Object chosen = request.getAttribute(CHOSEN_ATTRIBUTE);
        if (chosen instanceof Locale locale) {
            return locale;
        }
        if (chosen == null) {
            Locale remembered = supported(cookieValue(request));
            if (remembered != null) {
                return remembered;
            }
        }
        return fromAcceptLanguage(request.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        Locale choice = locale == null ? null : supported(locale.getLanguage());
        ResponseCookie.ResponseCookieBuilder cookie = ResponseCookie
                .from(COOKIE_NAME, choice == null ? "" : choice.getLanguage())
                .path("/")
                .httpOnly(true)
                .sameSite("Lax")
                .secure(request.isSecure())
                // An unsupported choice forgets the remembered one: the browser's language applies again.
                .maxAge(choice == null ? Duration.ZERO : MAX_AGE);
        if (response != null) {
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.build().toString());
        }
        // A forgotten choice is marked with a non-Locale value so this request ignores the old cookie too.
        request.setAttribute(CHOSEN_ATTRIBUTE, choice != null ? choice : Boolean.FALSE);
    }

    static Locale fromAcceptLanguage(String header) {
        if (header == null || header.isBlank()) {
            return DEFAULT;
        }
        try {
            // parse() sorts the ranges by weight, keeping the client's order for equal weights.
            for (Locale.LanguageRange range : Locale.LanguageRange.parse(header)) {
                if (range.getWeight() <= 0) {
                    continue;
                }
                Locale match = supported(range.getRange().split("-", 2)[0]);
                if (match != null) {
                    return match;
                }
            }
        } catch (IllegalArgumentException malformed) {
            return DEFAULT;
        }
        return DEFAULT;
    }

    private static String cookieValue(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE_NAME.equals(cookie.getName())) {
                    return cookie.getValue();
                }
            }
        }
        return null;
    }

    /** {@code es} or {@code it} exactly (language subtags are lower case), else null. */
    private static Locale supported(String language) {
        if ("es".equals(language)) {
            return SPANISH;
        }
        if ("it".equals(language)) {
            return ITALIAN;
        }
        return null;
    }
}
