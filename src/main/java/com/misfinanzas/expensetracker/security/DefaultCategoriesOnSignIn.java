package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.CategoryService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.LocaleResolver;

import java.util.function.BiConsumer;

/**
 * Runs on every sign-in (form login and remember-me): an account without a single category gets the default
 * categories, in the language the request is shown in (the {@code lang} cookie, else the browser's language,
 * see {@link com.misfinanzas.expensetracker.web.LanguageCookieLocaleResolver}). An account with at least one
 * category is never changed, and the check is one count query.
 *
 * <p>This backfills accounts created before registration seeded the defaults. A failure is logged and never
 * stops the sign-in. Not used in the demo profile, whose seeder brings its own categories.
 */
public class DefaultCategoriesOnSignIn implements BiConsumer<HttpServletRequest, AppUserPrincipal> {

    private static final Logger log = LoggerFactory.getLogger(DefaultCategoriesOnSignIn.class);

    private final CategoryService categories;
    private final LocaleResolver localeResolver;

    public DefaultCategoriesOnSignIn(CategoryService categories, LocaleResolver localeResolver) {
        this.categories = categories;
        this.localeResolver = localeResolver;
    }

    @Override
    public void accept(HttpServletRequest request, AppUserPrincipal principal) {
        try {
            int added = categories.seedDefaultsIfEmpty(principal.getUserId(), localeResolver.resolveLocale(request));
            if (added > 0) {
                log.info("Gave an account without categories the {} default ones on sign-in", added);
            }
        } catch (RuntimeException e) {
            log.warn("Could not give the account its default categories on sign-in", e);
        }
    }
}
