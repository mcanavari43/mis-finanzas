package com.misfinanzas.expensetracker.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;

import java.util.function.BiConsumer;

/**
 * Database-backed remember-me that also runs the sign-in hook (see {@link DefaultCategoriesOnSignIn}) when a
 * visitor without a session is signed back in from their cookie, as the form login's success handler does.
 */
public class SignInAwareRememberMeServices extends PersistentTokenBasedRememberMeServices {

    private final BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn;

    public SignInAwareRememberMeServices(String key, UserDetailsService userDetailsService,
                                         PersistentTokenRepository tokenRepository,
                                         BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn) {
        super(key, userDetailsService, tokenRepository);
        this.onSignIn = onSignIn;
    }

    /** Called only once the cookie has been accepted and the account checked (enabled, not locked). */
    @Override
    protected Authentication createSuccessfulAuthentication(HttpServletRequest request, UserDetails user) {
        Authentication authentication = super.createSuccessfulAuthentication(request, user);
        if (user instanceof AppUserPrincipal principal) {
            onSignIn.accept(request, principal);
        }
        return authentication;
    }
}
