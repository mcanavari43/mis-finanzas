package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Locale;

/**
 * Explicit ES/IT locale-switch endpoint (spec: "Multi-Locale UI").
 *
 * <p>Sets the session locale via the shared {@link LocaleResolver} and
 * redirects back to whichever page the switch was requested from, so the
 * UI language changes without a restart or data loss.
 */
@Controller
public class LocaleController {

    private static final Logger log = LoggerFactory.getLogger(LocaleController.class);

    private static final String DEFAULT_REDIRECT = "/dashboard";

    private final LocaleResolver localeResolver;

    public LocaleController(LocaleResolver localeResolver) {
        this.localeResolver = localeResolver;
    }

    @GetMapping("/locale/{lang}")
    public String switchLocale(@PathVariable String lang, HttpServletRequest request,
                                HttpServletResponse response) {
        localeResolver.setLocale(request, response, Locale.forLanguageTag(lang));
        String referer = request.getHeader("Referer");
        return "redirect:" + resolveSafeRedirect(referer);
    }

    /**
     * Only same-origin, relative paths are safe to redirect to (CWE-601:
     * open redirect via the client-controlled {@code Referer} header). A
     * path starting with a single {@code /} is relative; one starting with
     * {@code //} is protocol-relative and browsers treat it as an absolute
     * URL to a different host, so it must be rejected too.
     */
    private String resolveSafeRedirect(String referer) {
        if (referer == null || !referer.startsWith("/") || referer.startsWith("//")) {
            if (referer != null) {
                log.warn("Rejected unsafe locale-switch redirect target: {}", referer);
            }
            return DEFAULT_REDIRECT;
        }
        return referer;
    }
}
