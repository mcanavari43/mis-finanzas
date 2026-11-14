package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.security.ClientAddress;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.RegistrationSignIn;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.RegistrationRejectedException;
import com.misfinanzas.expensetracker.service.RegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Sign-up. With an invitation:  {@code GET /register?token=...} only checks the
 * link (read-only) and renders the form with the token in a hidden field;
 * {@code POST /register} redeems it, so the token travels in a query string
 * once (the invitation link) and in a request body afterwards, never in a URL
 * this controller builds.
 *
 * <p>Failed attempts on either verb are throttled per remote address ({@value #ATTEMPT_LIMIT} per
 * 15 minutes). Invalid, used, revoked, expired and unknown links are
 * indistinguishable. Neither the token nor a password is ever logged or echoed.
 *
 * <p>Without an invitation (public sign-up, only while {@code app.registration.open} is on): the same form with no
 * token. Every POST counts against {@value #SIGNUP_ATTEMPT_LIMIT} per 15 minutes per address, each created account
 * against {@code app.registration.max-per-ip-per-day} per 24 hours per address, and the service refuses once the
 * site-wide daily cap is reached. Addresses are keyed as {@link ClientAddress#of} (IPv6 by its /64). Like the
 * contact form, it has no captcha: a honeypot field, and a minimum fill time
 * ({@code app.registration.min-fill-seconds}) measured from the render instant the GET keeps in the session. A
 * filled honeypot, a too-fast POST or one with no render instant gets the form back, with the email and a note
 * asking to send it again, and creates nothing. While the switch is off, a request without a token is an
 * unusable link.
 */
@Controller
@RequestMapping("/register")
public class RegistrationController {

    static final int ATTEMPT_LIMIT = 20;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final int SIGNUP_ATTEMPT_LIMIT = 10;
    static final Duration DAY = Duration.ofDays(1);
    /** Session attribute: when the public sign-up form was rendered (the minimum fill time counts from it). */
    public static final String RENDERED_AT = RegistrationController.class.getName() + ".renderedAt";

    private static final Logger log = LoggerFactory.getLogger(RegistrationController.class);

    private final RegistrationService registration;
    private final AccountTokenService tokens;
    private final RateLimiter limiter;
    private final RegistrationSignIn signIn;
    private final Clock clock;
    private final Duration minFillTime;

    public RegistrationController(RegistrationService registration, AccountTokenService tokens,
                                  RateLimiter limiter, RegistrationSignIn signIn, Clock clock,
                                  @Value("${app.registration.min-fill-seconds:2}") long minFillSeconds) {
        if (minFillSeconds < 0) {
            throw new IllegalStateException("app.registration.min-fill-seconds must not be negative");
        }
        this.clock = clock;
        this.minFillTime = Duration.ofSeconds(minFillSeconds);
        this.registration = registration;
        this.tokens = tokens;
        this.limiter = limiter;
        this.signIn = signIn;
    }

    @GetMapping
    public String show(HttpServletRequest request, HttpServletResponse response, Model model) {
        // Read from the request, not bound to a handler argument: Spring logs argument values at TRACE.
        String token = request.getParameter("token");
        if (blocked(request)) {
            return page(Page.THROTTLED, response, model);
        }
        if (isOpenSignUp(token)) {
            request.getSession().setAttribute(RENDERED_AT, clock.instant());
            model.addAttribute("form", new RegistrationForm());
            return page(Page.FORM, response, model);
        }
        if (!tokens.isRedeemable(token, TokenPurpose.INVITATION)) {
            return failed(request, Page.INVALID, response, model);
        }
        RegistrationForm form = new RegistrationForm();
        form.setToken(token);
        model.addAttribute("form", form);
        return page(Page.FORM, response, model);
    }

    @PostMapping
    public String register(@ModelAttribute("form") RegistrationForm form, BindingResult bindingResult,
                           HttpServletRequest request, HttpServletResponse response, Locale locale,
                           Model model, RedirectAttributes redirect) {
        if (blocked(request)) {
            return page(Page.THROTTLED, response, model);
        }
        String password = form.getPassword();
        boolean mismatch = password == null || !password.equals(form.getConfirmPassword());
        // Whatever happens next, no password may travel back to the page or into a binding error.
        form.setPassword(null);
        form.setConfirmPassword(null);
        if (isOpenSignUp(form.getToken())) {
            return registerOpen(form, password, mismatch, bindingResult, request, response, locale, model, redirect);
        }
        if (mismatch) {
            bindingResult.rejectValue("confirmPassword", "register.password.mismatch");
            return page(Page.FORM, response, model);
        }
        try {
            registration.register(form.getToken(), form.getEmail(), password, locale);
            return signedIn(form.getEmail(), request, response, redirect);
        } catch (RegistrationRejectedException e) {
            if ("token".equals(e.getField())) {
                model.asMap().remove("form");
                return failed(request, Page.INVALID, response, model);
            }
            bindingResult.rejectValue(e.getField(), e.getMessageKey());
            return failed(request, Page.FORM, response, model);
        }
    }

    /** A request without an invitation token while public sign-up is on. */
    private boolean isOpenSignUp(String token) {
        return (token == null || token.isBlank()) && registration.isOpen();
    }

    private String registerOpen(RegistrationForm form, String password, boolean mismatch,
                                BindingResult bindingResult, HttpServletRequest request,
                                HttpServletResponse response, Locale locale, Model model,
                                RedirectAttributes redirect) {
        form.setToken(null);
        String address = ClientAddress.of(request.getRemoteAddr());
        // Every attempt counts, successful or not: a bot cycling addresses is bounded by the per-address caps, and
        // one address cannot probe which emails are registered faster than this.
        if (!limiter.tryAcquire(signUpAttemptKey(address), SIGNUP_ATTEMPT_LIMIT, WINDOW)
                || limiter.isBlocked(signUpAccountsKey(address), registration.openPolicy().maxPerIpPerDay(), DAY)) {
            return page(Page.THROTTLED, response, model);
        }
        boolean automated = looksAutomated(form, request);
        form.setWebsite(null); // never echoed back into the page
        if (automated) {
            // A person who tripped it (an expired session, a very fast password manager) just sends it again.
            request.getSession().setAttribute(RENDERED_AT, clock.instant());
            model.addAttribute("retry", true);
            return page(Page.FORM, response, model);
        }
        if (mismatch) {
            bindingResult.rejectValue("confirmPassword", "register.password.mismatch");
            return page(Page.FORM, response, model);
        }
        try {
            registration.registerOpen(form.getEmail(), password, locale);
        } catch (RegistrationRejectedException e) {
            if ("capacity".equals(e.getField())) {
                return page(Page.FULL, response, model);
            }
            if ("token".equals(e.getField())) {
                // The switch was turned off between the check and the call.
                model.asMap().remove("form");
                return page(Page.INVALID, response, model);
            }
            bindingResult.rejectValue(e.getField(), e.getMessageKey());
            return page(Page.FORM, response, model);
        }
        limiter.record(signUpAccountsKey(address), DAY);
        // The render instant stays while the form comes back with errors, and serves no further account.
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(RENDERED_AT);
        }
        return signedIn(form.getEmail(), request, response, redirect);
    }

    /** The account exists: sign it in and go straight to the app instead of the sign-in page. */
    private String signedIn(String email, HttpServletRequest request, HttpServletResponse response,
                            RedirectAttributes redirect) {
        signIn.signIn(email, request, response);
        AnalyticsEvent.REGISTRATION_COMPLETED.flash(redirect);
        return "redirect:/dashboard";
    }

    /** A filled honeypot, no render instant, or a POST sooner than a person can fill the form. */
    private boolean looksAutomated(RegistrationForm form, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Instant renderedAt = session != null && session.getAttribute(RENDERED_AT) instanceof Instant at ? at : null;
        if (form.isHoneypotFilled()) {
            log.info("Sign-up: refused a submission that filled the honeypot field");
            return true;
        }
        if (renderedAt == null) {
            return true;
        }
        if (clock.instant().isBefore(renderedAt.plus(minFillTime))) {
            log.info("Sign-up: refused a submission sent faster than a person can fill the form");
            return true;
        }
        return false;
    }

    /** Limiter key for sign-up attempts of a client address, already reduced by {@link ClientAddress#of}. */
    static String signUpAttemptKey(String address) {
        return "signup:" + address;
    }

    static String signUpAccountsKey(String address) {
        return "signup-accounts:" + address;
    }

    private static String key(HttpServletRequest request) {
        return "register:" + request.getRemoteAddr();
    }

    /** True when this address has used up its failed attempts; nothing is counted here. */
    private boolean blocked(HttpServletRequest request) {
        return limiter.isBlocked(key(request), ATTEMPT_LIMIT, WINDOW);
    }

    /**
     * Counts one failed attempt (unusable link, rejected registration) atomically. Valid
     * visits and successful registrations never count, so a real invitee is not locked out
     * by refreshing the page. The attempt that reaches the limit is answered 429 as well.
     */
    private String failed(HttpServletRequest request, Page page, HttpServletResponse response, Model model) {
        if (!limiter.tryAcquire(key(request), ATTEMPT_LIMIT, WINDOW)) {
            return page(Page.THROTTLED, response, model);
        }
        return page(page, response, model);
    }

    private static String page(Page page, HttpServletResponse response, Model model) {
        response.setStatus(page.status.value());
        model.addAttribute("page", page.name());
        return "register";
    }

    private enum Page {
        FORM(HttpStatus.OK),
        INVALID(HttpStatus.NOT_FOUND),
        THROTTLED(HttpStatus.TOO_MANY_REQUESTS),
        /** The site-wide daily cap of public sign-ups is reached. */
        FULL(HttpStatus.SERVICE_UNAVAILABLE);

        private final HttpStatus status;

        Page(HttpStatus status) {
            this.status = status;
        }
    }
}
