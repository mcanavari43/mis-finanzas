package com.misfinanzas.expensetracker.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.rememberme.CookieTheftException;
import org.springframework.security.web.authentication.rememberme.InvalidCookieException;
import org.springframework.security.web.authentication.rememberme.PersistentRememberMeToken;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;

/**
 * Database-backed remember-me that also runs the sign-in hook (see {@link DefaultCategoriesOnSignIn}) when a
 * visitor without a session is signed back in from their cookie, as the form login's success handler does.
 *
 * <p>It also tolerates two page requests redeeming the same cookie at once (two tabs restoring, a double tap).
 * Spring rotates the token on every redemption, so the second request would present the value the first one just
 * replaced, which it reads as cookie theft: it answers 500 and deletes every token of the user. Here:
 * <ul>
 *   <li>redemptions of one series are serialized, so two requests never both rotate from the same token;</li>
 *   <li>the value a rotation replaced is remembered for {@link #GRACE}; a request presenting exactly that value
 *       within the window is signed in (one session) without rotating again and without any remember-me
 *       Set-Cookie: the request that won the rotation delivers the new cookie to the browser;</li>
 *   <li>any other mismatch (an older value, an unknown one, the previous one after the window) is handled as
 *       before: all the user's tokens are removed and {@link CookieTheftException} is thrown.</li>
 * </ul>
 *
 * <p>Trade-off: someone holding a cookie that was just replaced can get at most one session from it within
 * {@link #GRACE} of the rotation, and never the new remember-me token. The window lives in memory of this JVM, which
 * is enough because production runs a single instance; a restart forgets it, which only makes the check stricter.
 * Series are never logged, only a short fingerprint of them.
 */
public class SignInAwareRememberMeServices extends PersistentTokenBasedRememberMeServices {

    /**
     * Long enough for the parallel requests of one restore to reach the server and be answered, short enough that
     * a replaced cookie is of no use to someone who copied it later.
     */
    public static final Duration GRACE = Duration.ofSeconds(30);

    /** Bound of the grace map; when full of live entries new rotations simply get no grace (strict behaviour). */
    static final int MAX_REMEMBERED_ROTATIONS = 10_000;

    private static final int TOKEN_BYTES = 16;
    private static final int LOCK_STRIPES = 64; // 2^6: the stripe is the top 6 bits of a salted hash

    private record Rotation(String previousToken, Instant rotatedAt) {
    }

    private final BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn;
    private final PersistentTokenRepository tokens;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Rotation> recentRotations = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> lastPurge;
    private final int maxRemembered;
    /** Random per boot, so nobody can pick series that share the stripe (and so the lock) of someone else's. */
    private final int stripeSalt = random.nextInt();
    private final ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];

    public SignInAwareRememberMeServices(String key, UserDetailsService userDetailsService,
                                         PersistentTokenRepository tokenRepository,
                                         BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn, Clock clock) {
        this(key, userDetailsService, tokenRepository, onSignIn, clock, MAX_REMEMBERED_ROTATIONS);
    }

    SignInAwareRememberMeServices(String key, UserDetailsService userDetailsService,
                                  PersistentTokenRepository tokenRepository,
                                  BiConsumer<HttpServletRequest, AppUserPrincipal> onSignIn, Clock clock,
                                  int maxRemembered) {
        super(key, userDetailsService, tokenRepository);
        this.onSignIn = onSignIn;
        this.tokens = tokenRepository;
        this.clock = clock;
        this.maxRemembered = maxRemembered;
        this.lastPurge = new AtomicReference<>(clock.instant());
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    /** Called only once the cookie has been accepted and the account checked (enabled, not locked). */
    @Override
    protected Authentication createSuccessfulAuthentication(HttpServletRequest request, UserDetails user) {
        Authentication authentication = super.createSuccessfulAuthentication(request, user);
        if (user instanceof AppUserPrincipal principal) {
            onSignIn.accept(request, principal);
        }
        return authentication;
    }

    /**
     * Only the original request may redeem the cookie. A forward or an error dispatch of the same request already had
     * its chance (or belongs to a request that must not have one, such as a static file answered 404): redeeming again
     * would present the token the first pass just rotated, which Spring Security reads as cookie theft, answers 500
     * and deletes every token of the user. {@code autoLogin} is final and returns null when there is no cookie.
     * The app has no async handlers (no Callable, DeferredResult, SSE emitter), so no legitimate redemption happens
     * on an ASYNC dispatch.
     */
    @Override
    protected String extractRememberMeCookie(HttpServletRequest request) {
        return request.getDispatcherType() == DispatcherType.REQUEST ? super.extractRememberMeCookie(request) : null;
    }

    /** Spring's redemption (same checks, same rotation) made atomic per series and tolerant of the just-replaced value. */
    @Override
    protected UserDetails processAutoLoginCookie(String[] cookieTokens, HttpServletRequest request,
                                                 HttpServletResponse response) {
        if (cookieTokens.length != 2) {
            throw new InvalidCookieException("Cookie token did not contain 2 tokens, but contained "
                    + cookieTokens.length);
        }
        String series = cookieTokens[0];
        String presented = cookieTokens[1];
        String username;
        ReentrantLock lock = lockFor(series);
        lock.lock();
        try {
            PersistentRememberMeToken current = tokens.getTokenForSeries(series);
            if (current == null) {
                throw new RememberMeAuthenticationException("No persistent token found for series "
                        + fingerprint(series));
            }
            boolean isCurrent = sameValue(presented, current.getTokenValue());
            boolean inGrace = !isCurrent && withinGrace(series, presented);
            if (!isCurrent && !inGrace) {
                recentRotations.remove(series);
                tokens.removeUserTokens(current.getUsername());
                throw new CookieTheftException("Invalid remember-me token (Series/token) mismatch. "
                        + "Implies previous cookie theft attack.");
            }
            if (current.getDate().getTime() + getTokenValiditySeconds() * 1000L < clock.millis()) {
                throw new RememberMeAuthenticationException("Remember-me login has expired");
            }
            if (inGrace) {
                // No Set-Cookie at all: the response of the request that rotated carries the new cookie.
                logger.info("Remember-me cookie of series " + fingerprint(series)
                        + " replaced moments ago accepted within the " + GRACE.toSeconds() + "s grace window");
            } else {
                rotate(current, presented, request, response);
            }
            username = current.getUsername();
        } finally {
            lock.unlock();
        }
        return getUserDetailsService().loadUserByUsername(username);
    }

    private void rotate(PersistentRememberMeToken current, String presented, HttpServletRequest request,
                        HttpServletResponse response) {
        String next = newTokenValue();
        try {
            tokens.updateToken(current.getSeries(), next, Date.from(clock.instant()));
        } catch (Exception ex) {
            logger.error("Failed to update token: ", ex);
            throw new RememberMeAuthenticationException("Autologin failed due to data access problem");
        }
        remember(current.getSeries(), presented);
        setCookie(new String[]{current.getSeries(), next}, getTokenValiditySeconds(), request, response);
    }

    private void remember(String series, String replacedValue) {
        Instant now = clock.instant();
        Instant last = lastPurge.get();
        if (Duration.between(last, now).compareTo(GRACE) >= 0 && lastPurge.compareAndSet(last, now)) {
            recentRotations.values().removeIf(rotation -> expired(rotation, now)); // at most once per GRACE
        }
        if (recentRotations.size() < maxRemembered || recentRotations.containsKey(series)) {
            recentRotations.put(series, new Rotation(replacedValue, now));
        }
    }

    /** Number of rotations currently remembered; for tests. */
    int rememberedRotations() {
        return recentRotations.size();
    }

    private boolean withinGrace(String series, String presented) {
        Rotation rotation = recentRotations.get(series);
        return rotation != null && !expired(rotation, clock.instant())
                && sameValue(presented, rotation.previousToken());
    }

    private ReentrantLock lockFor(String series) {
        int mixed = (series.hashCode() ^ stripeSalt) * 0x9E3779B1;
        return locks[mixed >>> 26]; // top 6 bits: 0..63
    }

    private static boolean expired(Rotation rotation, Instant now) {
        return Duration.between(rotation.rotatedAt(), now).compareTo(GRACE) > 0;
    }

    /** Constant time, so a probing client learns nothing from how long the comparison takes. */
    private static boolean sameValue(String presented, String stored) {
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), stored.getBytes(StandardCharsets.UTF_8));
    }

    /** Short and not reversible: enough to correlate log lines without exposing the series. */
    private static String fingerprint(String series) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(series.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String newTokenValue() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
