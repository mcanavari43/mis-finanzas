package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactAddress;
import com.misfinanzas.expensetracker.security.ClientAddress;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SlidingWindowRateLimiter;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.PasswordResetRequestService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * "Forgot password", linked from the sign-in page: asks for the account email and, if an account exists, has
 * {@link PasswordResetRequestService} email the reset link. Public on the production chain (SecurityConfig).
 *
 * <p>The answer never depends on the address: a well-formed one is always followed by the same confirmation, whether
 * or not an account exists, whether the honeypot or the fill-time check dropped it or the address has used up its
 * own limit. Only things that say nothing about the account get a different answer: an address that is not an email
 * (the form comes back), an expired page (the form comes back) and a connection over its limit (429). The checks
 * are the contact form's, with counters of their own:
 * <ul>
 *   <li>a honeypot field hidden by CSS, and a minimum fill time measured from the render instant kept in the
 *       session ({@code app.forgot-password.min-fill-seconds}); a POST with no render instant gets the form back
 *       with a note to try again;</li>
 *   <li>{@value #ADDRESS_LIMIT} requests per hour per client address (behind nginx, the forwarded address; IPv6 by
 *       its /64 prefix) and {@value #EMAIL_LIMIT} per hour per email, counted whether or not the account exists. The
 *       counters live in this controller's own in-memory limiter, so they never push the login, registration or reset
 *       counters out; emails are kept only as a hash. Nothing is stored.</li>
 * </ul>
 */
@Controller
@RequestMapping(ForgotPasswordController.PATH)
public class ForgotPasswordController {

    /** Exactly this path is public; it is linked from the sign-in page. */
    public static final String PATH = "/forgot-password";

    static final int ADDRESS_LIMIT = 5;
    static final int EMAIL_LIMIT = 3;
    static final Duration WINDOW = Duration.ofHours(1);
    static final String RENDERED_AT = ForgotPasswordController.class.getName() + ".renderedAt";

    private static final Logger log = LoggerFactory.getLogger(ForgotPasswordController.class);
    private static final String SENT = "redirect:" + PATH + "?sent";
    private static final String PAGE = "forgot-password";

    private final PasswordResetRequestService resets;
    /** Client addresses and email hashes live in separate tables, so a flood of one kind cannot evict the other. */
    private final RateLimiter addressLimiter;
    private final RateLimiter emailLimiter;
    private final Clock clock;
    private final Duration minFillTime;

    @Autowired
    public ForgotPasswordController(PasswordResetRequestService resets, Clock clock,
                                    @Value("${app.forgot-password.min-fill-seconds:2}") long minFillSeconds) {
        this(resets, clock, minFillSeconds, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
    }

    ForgotPasswordController(PasswordResetRequestService resets, Clock clock, long minFillSeconds, int maxKeys) {
        if (minFillSeconds < 0) {
            throw new IllegalStateException("app.forgot-password.min-fill-seconds must not be negative");
        }
        this.resets = resets;
        this.addressLimiter = new SlidingWindowRateLimiter(clock, maxKeys);
        this.emailLimiter = new SlidingWindowRateLimiter(clock, maxKeys);
        this.clock = clock;
        this.minFillTime = Duration.ofSeconds(minFillSeconds);
    }

    @GetMapping
    public String show(HttpServletRequest request, Model model) {
        if (request.getParameter("sent") != null) {
            model.addAttribute("sent", true);
            return PAGE;
        }
        request.getSession().setAttribute(RENDERED_AT, clock.instant());
        return PAGE;
    }

    @PostMapping
    public String submit(@RequestParam(name = "email", defaultValue = "") String email,
                         @RequestParam(name = "website", defaultValue = "") String website,
                         HttpServletRequest request, HttpServletResponse response, Locale locale, Model model) {
        HttpSession session = request.getSession(false);
        Instant renderedAt = session != null && session.getAttribute(RENDERED_AT) instanceof Instant at ? at : null;
        if (!website.isEmpty()) {
            log.info("Forgot password: dropped a submission that filled the honeypot field");
            forgetRender(session);
            return SENT;
        }
        if (renderedAt == null) {
            // Most likely an expired session: ask to send it again.
            request.getSession().setAttribute(RENDERED_AT, clock.instant());
            model.addAttribute("expired", true);
            return PAGE;
        }
        if (clock.instant().isBefore(renderedAt.plus(minFillTime))) {
            log.info("Forgot password: dropped a submission sent faster than a person can fill the form");
            return SENT;
        }
        String address = ContactAddress.wholeEmail(email).map(found -> found.toLowerCase(Locale.ROOT)).orElse(null);
        if (address == null) {
            model.addAttribute("invalidEmail", true);
            return PAGE;
        }
        if (!addressLimiter.tryAcquire(ClientAddress.of(request.getRemoteAddr()), ADDRESS_LIMIT, WINDOW)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            model.addAttribute("throttled", true);
            return PAGE;
        }
        // The counter holds a hash, not the address, and is spent whether or not the account exists.
        // Why 3 per hour is acceptable although anyone can spend it on someone else's address: every request an
        // attacker spends on the victim's address emails a valid link to the victim's own inbox, and earlier links
        // are not revoked, so the owner always holds a usable link from the attacker's own requests.
        if (emailLimiter.tryAcquire(TokenCodec.hash(address), EMAIL_LIMIT, WINDOW)) {
            resets.request(address, locale);
        }
        forgetRender(session);
        return SENT;
    }

    private static void forgetRender(HttpSession session) {
        if (session != null) {
            session.removeAttribute(RENDERED_AT);
        }
    }
}
