package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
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
 * scan action becomes manual entry).
 */
@ControllerAdvice
public class AppChromeAdvice {

    private final Environment environment;
    private final ObjectProvider<ReceiptExtractor> receiptExtractor;
    private final String repoUrl;

    public AppChromeAdvice(Environment environment, ObjectProvider<ReceiptExtractor> receiptExtractor,
                           @Value("${app.repo-url:}") String repoUrl) {
        this.environment = environment;
        this.receiptExtractor = receiptExtractor;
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

    @ModelAttribute("scanEnabled")
    public boolean scanEnabled() {
        ReceiptExtractor extractor = receiptExtractor.getIfAvailable();
        return extractor == null || !extractor.isDisabled();
    }
}
