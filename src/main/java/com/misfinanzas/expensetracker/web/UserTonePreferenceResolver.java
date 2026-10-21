package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Keeps the insights tone in {@code users.tone}, for the authenticated
 * account only. The account is the {@link AppUserPrincipal}'s id from the
 * security context; no request parameter, header or cookie can name another
 * one.
 *
 * <p>The cookie ({@link CookieTonePreferenceResolver}) is used instead when
 * there is no app account.
 */
@Primary
@Component
public class UserTonePreferenceResolver implements TonePreferenceResolver {

    private final UserRepository users;
    private final CookieTonePreferenceResolver cookies;

    public UserTonePreferenceResolver(UserRepository users, CookieTonePreferenceResolver cookies) {
        this.users = users;
        this.cookies = cookies;
    }

    @Override
    public Tone resolve(HttpServletRequest request) {
        Long userId = storedForUser();
        if (userId == null) {
            return cookies.resolve(request);
        }
        return users.findToneById(userId).map(Tone::fromValue).orElse(Tone.NORMAL);
    }

    @Override
    public void store(HttpServletRequest request, HttpServletResponse response, Tone tone) {
        Long userId = storedForUser();
        if (userId == null) {
            cookies.store(request, response, tone);
            return;
        }
        users.updateTone(userId, tone.key());
    }

    /** The id whose column holds the tone, or {@code null} when the cookie applies. */
    private Long storedForUser() {
        Authentication authentication = SecurityContextHolder.getContextHolderStrategy().getContext()
                .getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AppUserPrincipal principal) {
            return principal.getUserId();
        }
        return null;
    }
}
