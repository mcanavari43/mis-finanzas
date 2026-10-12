package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.CategoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Locale;

/**
 * Runs when the ES/IT switch changes the UI language: the signed-in account's default categories that still
 * carry their untouched name of the other language are translated into the chosen one (see
 * {@link CategoryService#translateDefaults}). The account comes from the security context, never from the
 * request; an anonymous visitor and an unsupported language change nothing.
 *
 * <p>A failure is logged and never stops the switch. Not used in the demo profile, whose one demo account is
 * shared by every visitor: one visitor's switch would rename the categories under everyone else.
 */
public class DefaultCategoriesOnLanguageSwitch {

    private static final Logger log = LoggerFactory.getLogger(DefaultCategoriesOnLanguageSwitch.class);

    private final CategoryService categories;

    public DefaultCategoriesOnLanguageSwitch(CategoryService categories) {
        this.categories = categories;
    }

    public void accept(Locale language) {
        if (language == null || !("es".equals(language.getLanguage()) || "it".equals(language.getLanguage()))) {
            return;
        }
        Authentication authentication = SecurityContextHolder.getContextHolderStrategy().getContext()
                .getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AppUserPrincipal principal)) {
            return;
        }
        try {
            int renamed = categories.translateDefaults(principal.getUserId(), language);
            if (renamed > 0) {
                log.info("Translated {} default categories after a language switch", renamed);
            }
        } catch (RuntimeException e) {
            log.warn("Could not translate the default categories after a language switch", e);
        }
    }
}
