package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
        return "redirect:" + (referer != null ? referer : DEFAULT_REDIRECT);
    }
}
