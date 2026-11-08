package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.UserRole;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.server.PathContainer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.net.URI;
import java.util.List;

/**
 * ADMIN accounts are admin-only: the finance app is off-limits to them. This is an allowlist of what an admin may
 * reach (the administration area, the account settings that are not about money, sign-in and sign-out, the
 * public pages and the static files), so a finance page added tomorrow is covered without touching anything here.
 * Everything else is answered with a redirect to {@link #HOME}.
 *
 * <p>It only acts on a signed-in ADMIN: anonymous visitors and USER accounts pass through untouched. The filter
 * runs after the authentication filters (form login state, remember-me), so a remember-me visit counts as signed in.
 */
public final class AdminOnlyAccess {

    /** Where an admin lands after signing in and where the finance pages send them. */
    public static final String HOME = "/admin";

    private final List<PathPattern> allowed;

    public AdminOnlyAccess(List<String> allowedPatterns) {
        this.allowed = allowedPatterns.stream().map(PathPatternParser.defaultInstance::parse).toList();
    }

    /** Whether an admin may open this path (no query, no context path). */
    public boolean allows(String path) {
        PathContainer container = PathContainer.parsePath(path);
        return allowed.stream().anyMatch(pattern -> pattern.matches(container));
    }

    /** Whether an admin may be sent to this absolute or relative URL, such as a saved request. */
    public boolean allowsUrl(String url) {
        try {
            String path = URI.create(url).getPath();
            return path != null && allows(path);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AppUserPrincipal principal
                && principal.getRole() == UserRole.ADMIN;
    }

    public OncePerRequestFilter filter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                if (isAdmin(SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication())
                        && !allows(request.getRequestURI().substring(request.getContextPath().length()))) {
                    response.sendRedirect(request.getContextPath() + HOME);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
    }
}
