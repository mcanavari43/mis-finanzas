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

import java.io.IOException;

/**
 * Makes the admin panel look like it does not exist to everyone but an administrator: a visitor who
 * is not signed in and a signed-in user who is not an admin both get a plain 404, never a login
 * redirect or a 403 that would confirm the area is there. The one exception is an administrator whose
 * form post lacks a valid CSRF token, who still gets the usual 403 (the token is what is wrong, not
 * their right to be there).
 */
public final class HiddenAdminHandlers implements AccessDeniedHandler, AuthenticationEntryPoint {

    private static final String ADMIN_AUTHORITY = "ROLE_ADMIN";

    private final AccessDeniedHandler forbidden = new AccessDeniedHandlerImpl();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException, jakarta.servlet.ServletException {
        if (accessDeniedException instanceof CsrfException && isAdmin(SecurityContextHolder.getContext().getAuthentication())) {
            forbidden.handle(request, response, accessDeniedException);
            return;
        }
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    private static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.isAuthenticated() && authentication.getAuthorities().stream()
                .anyMatch(authority -> ADMIN_AUTHORITY.equals(authority.getAuthority()));
    }
}
