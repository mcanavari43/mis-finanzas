package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Set;

/**
 * Model attributes every page's chrome needs: the insights tone and the current page URL for the tone selector,
 * plus the CSRF token loaded before the view renders.
 */
@ControllerAdvice
public class AppChromeAdvice {

    /**
     * Pages that render no form (the landing, the privacy notice and the contact form's thank-you): they get no
     * CSRF token, so an anonymous visitor, or a bot, is not given a session just for looking at them.
     */
    private static final Set<Class<?>> FORM_FREE_PAGES = Set.of(LandingController.class, PrivacyController.class,
            ContactSentController.class);

    private final ObjectProvider<TonePreferenceResolver> toneResolver;

    public AppChromeAdvice(ObjectProvider<TonePreferenceResolver> toneResolver) {
        this.toneResolver = toneResolver;
    }

    /**
     * Loads the CSRF token before the view renders. Spring Security defers it until the first form asks for it,
     * and a new token is stored in the session. When that form comes after the first buffer of HTML was already
     * sent, the session can no longer be created and the page is cut off mid-body.
     */
    @ModelAttribute
    public void loadCsrfToken(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) instanceof HandlerMethod handler
                && FORM_FREE_PAGES.contains(handler.getBeanType())) {
            return;
        }
        if (request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
            token.getToken();
        }
    }

    @ModelAttribute("tone")
    public Tone tone(HttpServletRequest request) {
        return toneResolver.getIfAvailable(CookieTonePreferenceResolver::new).resolve(request);
    }

    /** Path and query of this page, the return target of the tone selector. */
    @ModelAttribute("currentUrl")
    public String currentUrl(HttpServletRequest request) {
        // After a forward the original request is in the forward attributes (the 404 for hidden pages is a forward).
        Object forwardedUri = request.getAttribute("jakarta.servlet.forward.request_uri");
        Object forwardedQuery = request.getAttribute("jakarta.servlet.forward.query_string");
        String uri = forwardedUri instanceof String path ? path : request.getRequestURI();
        String query = forwardedUri instanceof String ? (forwardedQuery instanceof String q ? q : null)
                : request.getQueryString();
        return query == null ? uri : uri + "?" + query;
    }

}
