package com.misfinanzas.expensetracker.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.rememberme.CookieTheftException;
import org.springframework.security.web.authentication.rememberme.PersistentRememberMeToken;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SignInAwareRememberMeServicesTest {

    private static final String USER = "ana@example.com";
    private static final String SERIES = "series";
    private static final String FIRST = "first-value";

    /** A clock the test moves by hand. */
    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-03-01T10:00:00Z");

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Keeps the tokens in memory and counts how often they are rotated or wiped. */
    private static final class InMemoryTokens implements PersistentTokenRepository {
        final Map<String, PersistentRememberMeToken> bySeries = new ConcurrentHashMap<>();
        final AtomicInteger updates = new AtomicInteger();
        final AtomicInteger wipes = new AtomicInteger();
        volatile boolean failUpdates;

        @Override
        public void createNewToken(PersistentRememberMeToken token) {
            bySeries.put(token.getSeries(), token);
        }

        @Override
        public void updateToken(String series, String tokenValue, Date lastUsed) {
            if (failUpdates) {
                throw new IllegalStateException("database down");
            }
            updates.incrementAndGet();
            PersistentRememberMeToken old = bySeries.get(series);
            bySeries.put(series, new PersistentRememberMeToken(old.getUsername(), series, tokenValue, lastUsed));
        }

        @Override
        public PersistentRememberMeToken getTokenForSeries(String seriesId) {
            return bySeries.get(seriesId);
        }

        @Override
        public void removeUserTokens(String username) {
            wipes.incrementAndGet();
            bySeries.values().removeIf(token -> token.getUsername().equals(username));
        }
    }

    private final MutableClock clock = new MutableClock();
    private final InMemoryTokens tokens = new InMemoryTokens();
    private volatile boolean accountEnabled = true;
    private final UserDetailsService userDetails = name -> User.withUsername(name).password("x").roles("USER")
            .disabled(!accountEnabled).build();
    private final SignInAwareRememberMeServices services = servicesWithCap(SignInAwareRememberMeServices.MAX_REMEMBERED_ROTATIONS);

    private SignInAwareRememberMeServices servicesWithCap(int cap) {
        return new SignInAwareRememberMeServices("key", userDetails, tokens, (request, principal) -> { }, clock, cap);
    }

    private void storeToken(String value) {
        tokens.createNewToken(new PersistentRememberMeToken(USER, SERIES, value, Date.from(clock.instant())));
    }

    private static MockHttpServletRequest requestWith(String series, String value, DispatcherType type) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setDispatcherType(type);
        request.setCookies(new Cookie("remember-me",
                Base64.getEncoder().encodeToString((series + ":" + URLEncoder.encode(value, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8))));
        return request;
    }

    private Authentication redeem(String value, MockHttpServletResponse response) {
        return services.autoLogin(requestWith(SERIES, value, DispatcherType.REQUEST), response);
    }

    /** The token value the response tells the browser to keep. */
    private static String cookieValueOf(MockHttpServletResponse response) {
        Cookie cookie = response.getCookie("remember-me");
        assertThat(cookie).as("a remember-me Set-Cookie").isNotNull();
        String decoded = new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
        assertThat(decoded).startsWith(SERIES + ":");
        // Spring URL-encodes each part of the cookie before Base64-encoding it
        return URLDecoder.decode(decoded.substring(SERIES.length() + 1), StandardCharsets.UTF_8);
    }

    // ---- dispatch guard ------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = DispatcherType.class, names = {"ERROR", "FORWARD", "INCLUDE", "ASYNC"})
    void aDispatchOtherThanTheOriginalRequestNeverRedeemsTheCookie(DispatcherType type) {
        storeToken(FIRST);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(services.autoLogin(requestWith(SERIES, FIRST, type), response)).isNull();

        assertThat(tokens.updates).hasValue(0);
        assertThat(tokens.wipes).hasValue(0);
        assertThat(response.getCookies()).as("the cookie is neither renewed nor cancelled").isEmpty();
    }

    @Test
    void theOriginalRequestRedeemsAndRotatesTheToken() {
        storeToken(FIRST);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(redeem(FIRST, response)).isNotNull();

        assertThat(tokens.updates).hasValue(1);
        assertThat(cookieValueOf(response)).isEqualTo(tokens.bySeries.get(SERIES).getTokenValue()).isNotEqualTo(FIRST);
    }

    // ---- grace window --------------------------------------------------------

    @Test
    void thePreviousValueWithinTheWindowSignsInWithoutRotatingAndNeverReceivesTheCurrentToken() {
        storeToken(FIRST);
        MockHttpServletResponse first = new MockHttpServletResponse();
        redeem(FIRST, first);
        String current = cookieValueOf(first);
        clock.advance(SignInAwareRememberMeServices.GRACE);

        MockHttpServletResponse second = new MockHttpServletResponse();
        Authentication authentication = redeem(FIRST, second);

        assertThat(authentication).isNotNull();
        assertThat(tokens.updates).as("no second rotation").hasValue(1);
        assertThat(tokens.wipes).hasValue(0);
        assertThat(second.getCookies()).as("no remember-me Set-Cookie: v(N) is never handed to v(N-1)").isEmpty();
        assertThat(second.getHeaders("Set-Cookie")).isEmpty();
        assertThat(tokens.bySeries.get(SERIES).getTokenValue()).isEqualTo(current);
    }

    @Test
    void theGraceEntryIsReplacedByTheNextRotation() {
        storeToken(FIRST);
        MockHttpServletResponse one = new MockHttpServletResponse();
        redeem(FIRST, one);
        String second = cookieValueOf(one);
        redeem(second, new MockHttpServletResponse());

        assertThat(services.rememberedRotations()).isEqualTo(1);
        assertThat(redeem(second, new MockHttpServletResponse())).as("the value just replaced is accepted").isNotNull();
        assertThatThrownBy(() -> redeem(FIRST, new MockHttpServletResponse()))
                .as("the one before it no longer is").isInstanceOf(CookieTheftException.class);
    }

    @Test
    void theGraceWindowDoesNotExtendAnExpiredToken() {
        services.setTokenValiditySeconds(10);
        storeToken(FIRST);
        redeem(FIRST, new MockHttpServletResponse());
        clock.advance(Duration.ofSeconds(15)); // inside the 30s window, past the 10s validity

        assertThat(redeem(FIRST, new MockHttpServletResponse())).isNull(); // autoLogin swallows the expiry

        assertThat(tokens.wipes).as("expired, not stolen").hasValue(0);
    }

    @Test
    void aDisabledAccountIsNotSignedInThroughTheGraceWindowEither() {
        storeToken(FIRST);
        redeem(FIRST, new MockHttpServletResponse());
        accountEnabled = false;

        assertThat(redeem(FIRST, new MockHttpServletResponse())).isNull();
    }

    @Test
    void aFailedRotationLeavesNoGraceEntry() {
        storeToken(FIRST);
        tokens.failUpdates = true;

        assertThat(redeem(FIRST, new MockHttpServletResponse())).isNull(); // autoLogin swallows the data access failure

        assertThat(services.rememberedRotations()).isZero();
        tokens.failUpdates = false;
        assertThat(redeem(FIRST, new MockHttpServletResponse())).as("the token was never replaced").isNotNull();
    }

    @Test
    void whenTheGraceMapIsFullANewRotationGetsNoGraceAndTheOldValueIsTheftAsBefore() {
        SignInAwareRememberMeServices tiny = servicesWithCap(1);
        for (String series : List.of("s1", "s2")) {
            tokens.createNewToken(new PersistentRememberMeToken(USER, series, FIRST, Date.from(clock.instant())));
            tiny.autoLogin(requestWith(series, FIRST, DispatcherType.REQUEST), new MockHttpServletResponse());
        }

        assertThat(tiny.rememberedRotations()).isEqualTo(1);
        assertThat(tiny.autoLogin(requestWith("s1", FIRST, DispatcherType.REQUEST), new MockHttpServletResponse()))
                .as("s1 was remembered").isNotNull();
        assertThatThrownBy(() -> tiny.autoLogin(requestWith("s2", FIRST, DispatcherType.REQUEST),
                new MockHttpServletResponse())).as("s2 got no grace").isInstanceOf(CookieTheftException.class);
    }

    @Test
    void expiredGraceEntriesAreEvictedOncePerWindow() {
        storeToken(FIRST);
        redeem(FIRST, new MockHttpServletResponse());
        clock.advance(SignInAwareRememberMeServices.GRACE.plusSeconds(1));
        tokens.createNewToken(new PersistentRememberMeToken(USER, "other", FIRST, Date.from(clock.instant())));

        services.autoLogin(requestWith("other", FIRST, DispatcherType.REQUEST), new MockHttpServletResponse());

        assertThat(services.rememberedRotations()).as("the stale entry went, the new one stays").isEqualTo(1);
    }

    @Test
    void thePreviousValueAfterTheWindowIsCookieTheftAndWipesTheTokens() {
        storeToken(FIRST);
        redeem(FIRST, new MockHttpServletResponse());
        clock.advance(SignInAwareRememberMeServices.GRACE.plusSeconds(1));
        MockHttpServletResponse late = new MockHttpServletResponse();

        // autoLogin cancels the cookie and rethrows the theft exception, exactly as stock Spring does
        assertThatThrownBy(() -> redeem(FIRST, late)).isInstanceOf(CookieTheftException.class);

        assertThat(tokens.wipes).hasValue(1);
        assertThat(tokens.bySeries).isEmpty();
    }

    @Test
    void anUnknownValueIsCookieTheftAsBeforeEvenInsideTheWindow() {
        storeToken(FIRST);
        redeem(FIRST, new MockHttpServletResponse());

        assertThatThrownBy(() -> redeem("made-up-value", new MockHttpServletResponse()))
                .isInstanceOf(CookieTheftException.class);

        assertThat(tokens.wipes).hasValue(1);
        assertThat(tokens.bySeries).isEmpty();
    }

    @Test
    void aValueTwoRotationsOldIsCookieTheft() {
        storeToken(FIRST);
        MockHttpServletResponse one = new MockHttpServletResponse();
        redeem(FIRST, one);
        redeem(cookieValueOf(one), new MockHttpServletResponse());

        assertThatThrownBy(() -> redeem(FIRST, new MockHttpServletResponse())).isInstanceOf(CookieTheftException.class);

        assertThat(tokens.bySeries).isEmpty();
    }

    @Test
    void manyConcurrentRedemptionsOfTheSameCookieRotateOnceAndOnlyTheWinnerSetsTheCookie() throws Exception {
        storeToken(FIRST);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<MockHttpServletResponse> responses = Collections.synchronizedList(new ArrayList<>());
            List<Future<Authentication>> pending = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                pending.add(pool.submit(() -> {
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    go.await();
                    Authentication authentication = redeem(FIRST, response);
                    responses.add(response);
                    return authentication;
                }));
            }
            go.countDown();
            for (Future<Authentication> request : pending) {
                assertThat(request.get(20, TimeUnit.SECONDS)).as("every request is signed in").isNotNull();
            }

            assertThat(tokens.updates).as("rotations").hasValue(1);
            assertThat(tokens.wipes).hasValue(0);
            assertThat(tokens.bySeries).hasSize(1);
            String finalValue = tokens.bySeries.get(SERIES).getTokenValue();
            List<MockHttpServletResponse> withCookie = responses.stream()
                    .filter(response -> response.getCookie("remember-me") != null).toList();
            assertThat(responses).hasSize(threads);
            assertThat(withCookie).as("only the request that rotated sets the cookie").hasSize(1);
            assertThat(cookieValueOf(withCookie.get(0))).isEqualTo(finalValue);
        } finally {
            pool.shutdownNow();
        }
    }
}
