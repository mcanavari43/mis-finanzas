package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.repository.UserRepository;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;

import java.io.IOException;
import java.time.Clock;
import java.util.function.BiConsumer;

/**
 * What happens after a form login attempt. Every failure (unknown email, wrong
 * password, disabled account, anything else) is counted against the throttle
 * and answered with the same redirect (or the "paused" one once blocked, for known and unknown emails alike), so nothing reveals which accounts exist.
 * A success clears the email-and-address counter (not the address-wide one),
 * records the login time, runs the sign-in hook (the default categories for an account without any, see
 * {@link DefaultCategoriesOnSignIn}) and continues to the page that was asked for.
 */
public final class LoginOutcomeHandlers {

    private final RateLimiter limiter;
    private final UserRepository users;
    private final Clock clock;
    private final BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn;

    public LoginOutcomeHandlers(RateLimiter limiter, UserRepository users, Clock clock) {
        this(limiter, users, clock, (request, principal) -> { });
    }

    public LoginOutcomeHandlers(RateLimiter limiter, UserRepository users, Clock clock,
                                BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn) {
        this.limiter = limiter;
        this.users = users;
        this.clock = clock;
        this.onSignIn = onSignIn;
    }

    public AuthenticationFailureHandler failure() {
        AuthenticationFailureHandler error = new SimpleUrlAuthenticationFailureHandler(
                LoginThrottleFilter.LOGIN_ERROR_URL);
        AuthenticationFailureHandler locked = new SimpleUrlAuthenticationFailureHandler(
                LoginThrottleFilter.LOGIN_LOCKED_URL);
        return (request, response, exception) -> {
            String address = request.getRemoteAddr();
            LoginEmailMemory.remember(request, request.getParameter("email"));
            limiter.record(LoginThrottleFilter.emailKey(request.getParameter("email"), address),
                    LoginThrottleFilter.WINDOW);
            limiter.record(LoginThrottleFilter.ipKey(address), LoginThrottleFilter.WINDOW);
            // The failure that crosses the limit already learns the next attempt will be refused.
            boolean nowBlocked = LoginThrottleFilter.isBlocked(limiter, request.getParameter("email"), address);
            (nowBlocked ? locked : error).onAuthenticationFailure(request, response, exception);
        };
    }

    public AuthenticationSuccessHandler success(String defaultTargetUrl) {
        return success(defaultTargetUrl, null);
    }

    /**
     * An ADMIN goes to {@link AdminOnlyAccess#HOME} unless they were sent to the login page from a page they may
     * open (a saved request to a finance page is dropped); everyone else continues to the page that was asked for.
     */
    public AuthenticationSuccessHandler success(String defaultTargetUrl, AdminOnlyAccess adminAccess) {
        SavedRequestAwareAuthenticationSuccessHandler redirect = new SavedRequestAwareAuthenticationSuccessHandler();
        redirect.setDefaultTargetUrl(defaultTargetUrl);
        SavedRequestAwareAuthenticationSuccessHandler adminRedirect =
                new SavedRequestAwareAuthenticationSuccessHandler();
        adminRedirect.setDefaultTargetUrl(AdminOnlyAccess.HOME);
        HttpSessionRequestCache cache = new HttpSessionRequestCache();
        return (request, response, authentication) -> {
            LoginEmailMemory.recall(request); // forget any email kept from an earlier failed attempt
            limiter.clear(LoginThrottleFilter.emailKey(authentication.getName(), request.getRemoteAddr()));
            if (authentication.getPrincipal() instanceof AppUserPrincipal principal) {
                users.recordLogin(principal.getUserId(), clock.instant());
                onSignIn.accept(request, principal);
            }
            if (adminAccess != null && AdminOnlyAccess.isAdmin(authentication)) {
                SavedRequest saved = cache.getRequest(request, response);
                if (saved != null && !adminAccess.allowsUrl(saved.getRedirectUrl())) {
                    cache.removeRequest(request, response);
                }
                adminRedirect.onAuthenticationSuccess(request, response, authentication);
                return;
            }
            redirect.onAuthenticationSuccess(request, response, authentication);
        };
    }
}
