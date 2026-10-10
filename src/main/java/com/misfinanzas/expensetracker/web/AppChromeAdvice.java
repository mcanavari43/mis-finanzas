package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Model attributes every page's chrome needs: whether this is the public
 * demo (banner), the optional repository link ({@code app.repo-url}, empty
 * means no link) and whether receipt scanning is available (otherwise the
 * scan action becomes manual entry), plus the insights tone and the current
 * page URL for the tone selector.
 */
@ControllerAdvice
public class AppChromeAdvice {

    private final Environment environment;
    private final ObjectProvider<ReceiptExtractionService> receiptExtractor;
    private final ObjectProvider<TonePreferenceResolver> toneResolver;
    private final String repoUrl;

    public AppChromeAdvice(Environment environment, ObjectProvider<ReceiptExtractionService> receiptExtractor,
                           ObjectProvider<TonePreferenceResolver> toneResolver, @Value("${app.repo-url:}") String repoUrl) {
        this.environment = environment;
        this.receiptExtractor = receiptExtractor;
        this.toneResolver = toneResolver;
        this.repoUrl = repoUrl == null ? "" : repoUrl.trim();
    }

    @ModelAttribute("demoMode")
    public boolean demoMode() {
        return environment.acceptsProfiles(Profiles.of("demo"));
    }

    @ModelAttribute("repoUrl")
    public String repoUrl() {
        // Only absolute https links are rendered.
        return repoUrl.startsWith("https://") ? repoUrl : "";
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

    @ModelAttribute("scanEnabled")
    public boolean scanEnabled() {
        ReceiptExtractionService extractor = receiptExtractor.getIfAvailable();
        return extractor == null || !extractor.isDisabled();
    }
}
