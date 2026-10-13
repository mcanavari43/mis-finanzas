package com.misfinanzas.expensetracker.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Throttles failed form logins: 5 failures per 15 minutes per email and
 * address, and 50 per 15 minutes per address. While blocked, even the correct
 * password is refused: the request never reaches the authentication filter and
 * is sent to the "sign-in paused" notice. The lock depends only on the typed email
 * and the address, never on whether the account exists, so that notice reveals nothing about accounts.
 *
 * <p>The failures themselves are recorded by {@link LoginOutcomeHandlers}. Built
 * with {@code new} in the security chain (not a bean), like the other chain filters.
 */
public final class LoginThrottleFilter extends OncePerRequestFilter {

    public static final int EMAIL_IP_LIMIT = 5;
    public static final int IP_LIMIT = 50;
    public static final Duration WINDOW = Duration.ofMinutes(15);
    static final String LOGIN_ERROR_URL = "/login?error";
    static final String LOGIN_LOCKED_URL = "/login?locked";

    private static final RequestMatcher LOGIN_POST = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/login");

    private final RateLimiter limiter;

    public LoginThrottleFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    /**
     * Counter key for one email from one address. The email is normalized like
     * the login does and then hashed, so a client-controlled value of any size
     * (a form post can be megabytes) costs a fixed-size key.
     */
    public static String emailKey(String email, String remoteAddress) {
        return "login:" + sha256Hex(normalize(email)) + "|" + remoteAddress;
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 is mandatory in every JRE
        }
    }

    /** True when this email from this address, or the address as a whole, is over its limit. */
    static boolean isBlocked(RateLimiter limiter, String email, String address) {
        return limiter.isBlocked(emailKey(email, address), EMAIL_IP_LIMIT, WINDOW)
                || limiter.isBlocked(ipKey(address), IP_LIMIT, WINDOW);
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
            LoginEmailMemory.remember(request, request.getParameter("email"));
            response.sendRedirect(request.getContextPath() + LOGIN_LOCKED_URL);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isBlocked(HttpServletRequest request) {
        return isBlocked(limiter, request.getParameter("email"), request.getRemoteAddr());
    }
}
