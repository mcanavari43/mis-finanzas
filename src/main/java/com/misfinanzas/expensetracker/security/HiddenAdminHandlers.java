package com.misfinanzas.expensetracker.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;

import org.springframework.web.servlet.resource.ResourceUrlEncodingFilter;

import java.io.IOException;

/**
 * Makes the admin panel look like it does not exist to everyone but an administrator: a visitor who
 * is not signed in and a signed-in user who is not an admin both get a plain 404, never a login
 * redirect or a 403 that would confirm the area is there. The one exception is an administrator whose
 * form post lacks a valid CSRF token, who still gets the usual 403 (the token is what is wrong, not
 * their right to be there). Both 404 answers are indistinguishable from the one for an unknown path.
 */
public final class HiddenAdminHandlers implements AccessDeniedHandler, AuthenticationEntryPoint {

    private static final String ADMIN_AUTHORITY = "ROLE_ADMIN";

    /** A path no controller and no static resource serves. */
    public static final String UNMAPPED_PATH = "/__not-found__";

    private final AccessDeniedHandler forbidden = new AccessDeniedHandlerImpl();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException, jakarta.servlet.ServletException {
        if (accessDeniedException instanceof CsrfException && isAdmin(SecurityContextHolder.getContext().getAuthentication())) {
            forbidden.handle(request, response, accessDeniedException);
            return;
        }
        notFound(request, response);
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException, jakarta.servlet.ServletException {
        notFound(request, response);
    }

    /**
     * Answers exactly as the application answers any path it does not know: the request is forwarded to a
     * path nothing is mapped to, so the same exception handling renders the same localized page with the
     * same headers (a bare {@code sendError} would produce the container's JSON or plain error instead, which
     * tells the two apart). The forward passes through the security chain again, which allows exactly this
     * forward to this path (see SecurityConfig) and nothing else.
     */
    private static void notFound(HttpServletRequest request, HttpServletResponse response)
            throws IOException, jakarta.servlet.ServletException {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        // The resource-URL filter normally wraps the response before the dispatcher; the security chain runs
        // earlier, so apply it here too, or the page would carry un-hashed /css and /js links.
        new ResourceUrlEncodingFilter().doFilter(request, response,
                (forwardedRequest, forwardedResponse) -> forwardedRequest.getRequestDispatcher(UNMAPPED_PATH)
                        .forward(forwardedRequest, forwardedResponse));
    }

    private static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.isAuthenticated() && authentication.getAuthorities().stream()
                .anyMatch(authority -> ADMIN_AUTHORITY.equals(authority.getAuthority()));
    }
}
