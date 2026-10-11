package com.misfinanzas.expensetracker.web;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.security.Principal;

/**
 * The public privacy notice. Anonymous visitors reach it on the production
 * chain (SecurityConfig); signed-in users see the same page with a way back to
 * the app. The demo signs every visitor in, so there it is simply a page.
 */
@Controller
public class PrivacyController {

    /** Exactly this path is public; it is linked from the landing, sign-in, sign-up and settings pages. */
    public static final String PATH = "/privacidad";

    private final ContactLinks contactLinks;

    public PrivacyController(ContactLinks contactLinks) {
        this.contactLinks = contactLinks;
    }

    /** {@code principal} is null for an anonymous visitor (Spring Security hides the anonymous token). */
    @GetMapping(PATH)
    public String privacy(Principal principal, Model model) {
        model.addAttribute("telegramUrl", contactLinks.telegramUrl());
        model.addAttribute("signedIn", principal != null);
        return "privacy";
    }
}
