package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class LoginThrottleFilterTest {

    @Test
    void theEmailPartOfTheKeyIsNormalizedLikeTheLoginDoes() {
        assertThat(LoginThrottleFilter.emailKey("  Ana@Example.COM ", "10.0.0.1"))
                .isEqualTo(LoginThrottleFilter.emailKey("ana@example.com", "10.0.0.1"));
        assertThat(LoginThrottleFilter.emailKey("ana@example.com", "10.0.0.1"))
                .isNotEqualTo(LoginThrottleFilter.emailKey("ana@example.com", "10.0.0.2"))
                .isNotEqualTo(LoginThrottleFilter.emailKey("ben@example.com", "10.0.0.1"));
    }

    @Test
    void aHugeEmailCannotInflateTheKey() {
        String huge = "a".repeat(2_000_000) + "@example.com";
        String otherHuge = "b".repeat(2_000_000) + "@example.com";

        String key = LoginThrottleFilter.emailKey(huge, "10.0.0.1");

        assertThat(key.length()).isLessThan(200);
        assertThat(key).isNotEqualTo(LoginThrottleFilter.emailKey(otherHuge, "10.0.0.1"));
        assertThat(LoginThrottleFilter.emailKey(null, "10.0.0.1")).isEqualTo(LoginThrottleFilter.emailKey("", "10.0.0.1"));
    }

    private static MockHttpServletRequest loginPost(String email) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
        request.setServletPath("/login");
        request.setRemoteAddr("10.0.0.1");
        request.setParameter("email", email);
        return request;
    }

    private static RateLimiter limiterBlocking(String email) {
        RateLimiter limiter = new SlidingWindowRateLimiter(Clock.systemUTC(), 1000);
        for (int i = 0; i < LoginThrottleFilter.EMAIL_IP_LIMIT; i++) {
            limiter.record(LoginThrottleFilter.emailKey(email, "10.0.0.1"), LoginThrottleFilter.WINDOW);
        }
        return limiter;
    }

    @Test
    void aBlockedAttemptIsRedirectedToTheLockedPageWithoutReachingTheLogin() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse response = new MockHttpServletResponse();

        new LoginThrottleFilter(limiterBlocking("ana@example.com"))
                .doFilter(loginPost("ana@example.com"), response, chain);

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?locked");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void aBlockedAttemptKeepsTheTypedEmailOutOfTheUrlButInTheSession() throws Exception {
        MockHttpServletRequest request = loginPost("ana@example.com");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new LoginThrottleFilter(limiterBlocking("ana@example.com")).doFilter(request, response, mock(FilterChain.class));

        assertThat(response.getRedirectedUrl()).doesNotContain("ana");
        assertThat(LoginEmailMemory.recall(request)).isEqualTo("ana@example.com");
    }

    @Test
    void aFailedLoginKeepsTheTypedEmailOutOfTheUrlButInTheSession() throws Exception {
        var failure = new LoginOutcomeHandlers(new SlidingWindowRateLimiter(Clock.systemUTC(), 1000),
                mock(UserRepository.class), Clock.systemUTC()).failure();
        MockHttpServletRequest request = loginPost("nobody@example.com");
        MockHttpServletResponse response = new MockHttpServletResponse();

        failure.onAuthenticationFailure(request, response, new BadCredentialsException("x"));

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?error");
        assertThat(LoginEmailMemory.recall(request)).isEqualTo("nobody@example.com");
    }

    @Test
    void aSuccessfulLoginLeavesNoRememberedEmailBehind() throws Exception {
        var handlers = new LoginOutcomeHandlers(new SlidingWindowRateLimiter(Clock.systemUTC(), 1000),
                mock(UserRepository.class), Clock.systemUTC());
        MockHttpServletRequest request = loginPost("ana@example.com");
        LoginEmailMemory.remember(request, "ana@example.com");

        handlers.success("/dashboard").onAuthenticationSuccess(request, new MockHttpServletResponse(),
                new org.springframework.security.authentication.TestingAuthenticationToken("ana@example.com", "x"));

        assertThat(LoginEmailMemory.recall(request)).isNull();
    }

    @Test
    void anUnknownEmailGetsTheSameLockedBehaviourAsAKnownOne() throws Exception {
        // The lock is keyed on the typed email and address only, so it cannot reveal which accounts exist.
        for (String email : new String[] {"ana@example.com", "nobody@example.com"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();

            new LoginThrottleFilter(limiterBlocking(email))
                    .doFilter(loginPost(email), response, mock(FilterChain.class));

            assertThat(response.getRedirectedUrl()).as(email).isEqualTo("/login?locked");
        }
    }

    /**
     * Only a POST to exactly /login is throttled: with the email blocked, these requests still pass through
     * untouched. The request is built as a container would build it, with the same path as request URI and as
     * servlet path (the dispatcher servlet is mapped to "/" and there is no context path).
     */
    @ParameterizedTest(name = "{0} {1} is not throttled")
    @CsvSource({
            "GET, /login",
            "PUT, /login",
            "HEAD, /login",
            "OPTIONS, /login",
            "post, /login",
            "POST, /login/",
            "POST, /LOGIN",
            "POST, /Login",
            "POST, /login/x",
            "POST, /x/login",
            "POST, /loginx",
            "POST, /logout",
            "POST, /"
    })
    void onlyAPostToExactlyTheLoginPathIsThrottled(String method, String path) throws Exception {
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse response = new MockHttpServletResponse();

        new LoginThrottleFilter(limiterBlocking("ana@example.com"))
                .doFilter(request(method, path, "ana@example.com"), response, chain);

        verify(chain).doFilter(any(), any());
        assertThat(response.getRedirectedUrl()).isNull();
    }

    @Test
    void aBlockedPostWithAQueryStringIsStillThrottled() throws Exception {
        MockHttpServletRequest request = request("POST", "/login", "ana@example.com");
        request.setQueryString("continue");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        new LoginThrottleFilter(limiterBlocking("ana@example.com")).doFilter(request, response, chain);

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?locked");
        verify(chain, never()).doFilter(any(), any());
    }

    private static MockHttpServletRequest request(String method, String path, String email) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        request.setRemoteAddr("10.0.0.1");
        request.setParameter("email", email);
        return request;
    }

    @Test
    void anUnblockedAttemptContinuesDownTheChain() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletRequest request = loginPost("ana@example.com");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new LoginThrottleFilter(new SlidingWindowRateLimiter(Clock.systemUTC(), 1000))
                .doFilter(request, response, chain);

        verify(chain).doFilter(any(), any());
        assertThat(response.getRedirectedUrl()).isNull();
    }

    @Test
    void theFailureThatCrossesTheLimitAlreadyGoesToTheLockedPage() throws Exception {
        RateLimiter limiter = new SlidingWindowRateLimiter(Clock.systemUTC(), 1000);
        var failure = new LoginOutcomeHandlers(limiter, mock(UserRepository.class), Clock.systemUTC()).failure();
        for (int i = 1; i <= LoginThrottleFilter.EMAIL_IP_LIMIT; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();

            failure.onAuthenticationFailure(loginPost("ana@example.com"), response, new BadCredentialsException("x"));

            assertThat(response.getRedirectedUrl()).as("failure " + i)
                    .isEqualTo(i < LoginThrottleFilter.EMAIL_IP_LIMIT ? "/login?error" : "/login?locked");
        }
    }
}
