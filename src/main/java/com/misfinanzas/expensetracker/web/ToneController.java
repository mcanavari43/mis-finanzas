package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.view.RedirectView;

/**
 * Sets the insights tone from the emoji selector (a plain same-origin POST
 * form, so it works without JS and passes SameOriginWriteFilter) and
 * redirects back to the page it came from, period and currency included.
 * The {@code returnTo} target is validated exactly like the locale switch's
 * Referer ({@link SafeRedirects}); anything unsafe goes to the dashboard.
 */
@Controller
public class ToneController {

    private static final Logger log = LoggerFactory.getLogger(ToneController.class);
    private static final String DEFAULT_REDIRECT = "/dashboard";

    private final TonePreferenceResolver tonePreferenceResolver;

    public ToneController(TonePreferenceResolver tonePreferenceResolver) {
        this.tonePreferenceResolver = tonePreferenceResolver;
    }

    @PostMapping("/tone")
    public RedirectView setTone(@RequestParam(required = false) String tone,
                                @RequestParam(required = false) String returnTo,
                                HttpServletRequest request, HttpServletResponse response) {
        tonePreferenceResolver.store(request, response, Tone.fromValue(tone));
        String target = SafeRedirects.toSameOriginPath(returnTo, request);
        if (target == null) {
            if (returnTo != null) {
                log.warn("Rejected unsafe tone-switch redirect target: {}", LogSanitizer.clean(returnTo));
            }
            target = DEFAULT_REDIRECT;
        }
        return LocaleController.verbatimRedirect(target);
    }
}
