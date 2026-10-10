package com.misfinanzas.expensetracker.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.security.Principal;

/**
 * The bare domain. Anonymous visitors get the public landing page (a short
 * guided tour of the app); a signed-in user goes straight to the dashboard.
 *
 * <p>Only the production chain lets anonymous visitors reach {@code /}
 * (SecurityConfig). The demo signs every visitor in, so there {@code /} always
 * redirects to the dashboard, as before.
 */
@Controller
public class LandingController {

    /** The screenshot shared in link previews (Open Graph). */
    static final String PREVIEW_IMAGE = "/landing/dashboard-light.webp";

    private final ContactLinks contactLinks;
    private final String publicBaseUrl;

    public LandingController(ContactLinks contactLinks, @Value("${app.public-base-url:}") String publicBaseUrl) {
        this.contactLinks = contactLinks;
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.publicBaseUrl = base;
    }

    /** {@code principal} is null for an anonymous visitor (Spring Security hides the anonymous token). */
    @GetMapping("/")
    public String root(Principal principal, Model model) {
        if (principal != null) {
            return "redirect:/dashboard";
        }
        model.addAttribute("telegramUrl", contactLinks.telegramUrl());
        // Link previews need absolute URLs; without a configured public address the tags are left out.
        model.addAttribute("canonicalUrl", publicBaseUrl.isEmpty() ? null : publicBaseUrl + "/");
        model.addAttribute("previewImageUrl", publicBaseUrl.isEmpty() ? null : publicBaseUrl + PREVIEW_IMAGE);
        return "landing";
    }
}
