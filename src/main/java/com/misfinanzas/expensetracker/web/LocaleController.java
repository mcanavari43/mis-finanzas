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

import java.net.URI;
import java.net.URISyntaxException;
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
        RedirectView redirect = new RedirectView(resolveSafeRedirect(referer, request), true);
        redirect.setExpandUriTemplateVariables(false);
        return redirect;
    }

    /**
     * Only same-origin targets are safe to redirect to (CWE-601: open
     * redirect via the client-controlled {@code Referer} header).
     *
     * <p>Browsers send absolute Referers ({@code http://host:port/path?q}),
     * so an absolute URL is accepted when its scheme is http(s), it carries
     * no user info, and its host and port match the current request (Tomcat
     * derives {@link HttpServletRequest#getServerName()} and
     * {@link HttpServletRequest#getServerPort()} from the {@code Host}
     * header). Only its path and query are kept, so the redirect stays
     * relative. A bare relative path starting with a single {@code /} is
     * also accepted; {@code //host} is protocol-relative and backslashes are
     * normalized to slashes by browsers ({@code /\host}), so both are
     * rejected, as are control characters.
     */
    private String resolveSafeRedirect(String referer, HttpServletRequest request) {
        if (referer == null) {
            return DEFAULT_REDIRECT;
        }
        String target = toSameOriginPath(referer, request);
        if (target == null) {
            log.warn("Rejected unsafe locale-switch redirect target: {}", LogSanitizer.clean(referer));
            return DEFAULT_REDIRECT;
        }
        return target;
    }

    private String toSameOriginPath(String referer, HttpServletRequest request) {
        if (referer.indexOf('\\') >= 0 || referer.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            return null;
        }
        if (referer.startsWith("/")) {
            return isSafeRelativePath(referer) ? referer : null;
        }
        URI uri;
        try {
            uri = new URI(referer);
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
        String target = uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
        return isSafeRelativePath(target) ? target : null;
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
