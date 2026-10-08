package com.misfinanzas.expensetracker.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.function.Supplier;

/**
 * Signs every request of the public demo in as the seeded demo user, through
 * the normal security chain (so authorization and CSRF still apply). The
 * login lives only for the request: it is never saved to the session.
 *
 * <p>This class must never be a Spring bean. A {@code Filter} bean is
 * auto-registered as a servlet filter in every profile, which would sign
 * everyone in on a real deployment. It is created with {@code new} inside the
 * demo security chain only, and {@code ProfileGuard} refuses to start the demo
 * next to a deploy profile.
 */
public final class DemoAutoLoginFilter extends OncePerRequestFilter {

    private final Supplier<AppUserPrincipal> demoUser;
    private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

    public DemoAutoLoginFilter(Supplier<AppUserPrincipal> demoUser) {
        this.demoUser = demoUser;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (contextHolder.getContext().getAuthentication() != null) {
            chain.doFilter(request, response);
            return;
        }
        AppUserPrincipal principal = demoUser.get();
        SecurityContext context = contextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        contextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            contextHolder.clearContext();
        }
    }
}
