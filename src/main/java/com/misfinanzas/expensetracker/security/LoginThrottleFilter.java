package com.misfinanzas.expensetracker.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Locale;

/**
 * Throttles failed form logins: 5 failures per 15 minutes per email and
 * address, and 50 per 15 minutes per address. While blocked, even the correct
 * password is refused: the request never reaches the authentication filter and
 * gets the same generic redirect as any other failure.
 *
 * <p>The failures themselves are recorded by {@link LoginOutcomeHandlers}. Built
 * with {@code new} in the security chain (not a bean), like the other chain filters.
 */
public final class LoginThrottleFilter extends OncePerRequestFilter {

    public static final int EMAIL_IP_LIMIT = 5;
    public static final int IP_LIMIT = 50;
    public static final Duration WINDOW = Duration.ofMinutes(15);
    static final String LOGIN_ERROR_URL = "/login?error";

    private static final RequestMatcher LOGIN_POST = new AntPathRequestMatcher("/login", "POST");

    private final RateLimiter limiter;

    public LoginThrottleFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    /** Counter key for one email from one address; the email is normalized like the login does. */
    public static String emailKey(String email, String remoteAddress) {
        return "login:" + normalize(email) + "|" + remoteAddress;
    }

    public static String ipKey(String remoteAddress) {
        return "login-ip:" + remoteAddress;
    }

    private static String normalize(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (LOGIN_POST.matches(request) && isBlocked(request)) {
            response.sendRedirect(request.getContextPath() + LOGIN_ERROR_URL);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isBlocked(HttpServletRequest request) {
        String address = request.getRemoteAddr();
        return limiter.isBlocked(emailKey(request.getParameter("email"), address), EMAIL_IP_LIMIT, WINDOW)
                || limiter.isBlocked(ipKey(address), IP_LIMIT, WINDOW);
    }
}
