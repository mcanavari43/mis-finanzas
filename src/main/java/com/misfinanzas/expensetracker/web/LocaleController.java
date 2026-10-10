package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.view.RedirectView;

import java.util.Locale;

/**
 * Explicit ES/IT locale-switch endpoint (spec: "Multi-Locale UI").
 *
 * <p>Stores the choice via the shared {@link LocaleResolver} (the {@code lang}
 * cookie, see {@link LanguageCookieLocaleResolver}) and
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

    /**
     * Returns a {@link RedirectView} rather than a {@code "redirect:"} view
     * name so the target is used verbatim: braces in a Referer query (e.g.
     * {@code /x?a={y}}) must not be expanded as URI template variables, which
     * would fail with a 400.
     */
    @GetMapping("/locale/{lang}")
    public RedirectView switchLocale(@PathVariable String lang, HttpServletRequest request,
                                     HttpServletResponse response) {
        localeResolver.setLocale(request, response, Locale.forLanguageTag(lang));
        String referer = request.getHeader("Referer");
        return verbatimRedirect(resolveSafeRedirect(referer, request));
    }

    static RedirectView verbatimRedirect(String target) {
        RedirectView redirect = new RedirectView(target, true);
        redirect.setExpandUriTemplateVariables(false);
        return redirect;
    }

    /**
     * Only same-origin targets are safe to redirect to (CWE-601: open
     * redirect via the client-controlled {@code Referer} header); browsers
     * send absolute Referers, see {@link SafeRedirects} for the accepted forms.
     */
    private String resolveSafeRedirect(String referer, HttpServletRequest request) {
        if (referer == null) {
            return DEFAULT_REDIRECT;
        }
        String target = SafeRedirects.toSameOriginPath(referer, request);
        if (target == null) {
            log.warn("Rejected unsafe locale-switch redirect target: {}", LogSanitizer.clean(referer));
            return DEFAULT_REDIRECT;
        }
        return target;
    }
}
