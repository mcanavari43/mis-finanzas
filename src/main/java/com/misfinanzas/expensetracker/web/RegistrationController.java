package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.RegistrationRejectedException;
import com.misfinanzas.expensetracker.service.RegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Duration;
import java.util.Locale;

/**
 * Invitation-only sign-up. {@code GET /register?token=...} only checks the
 * link (read-only) and renders the form with the token in a hidden field;
 * {@code POST /register} redeems it, so the token travels in a query string
 * once (the invitation link) and in a request body afterwards, never in a URL
 * this controller builds.
 *
 * <p>Failed attempts on either verb are throttled per remote address ({@value #ATTEMPT_LIMIT} per
 * 15 minutes). Invalid, used, revoked, expired and unknown links are
 * indistinguishable. Neither the token nor a password is ever logged or echoed.
 */
@Controller
@RequestMapping("/register")
public class RegistrationController {

    static final int ATTEMPT_LIMIT = 20;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final RegistrationService registration;
    private final AccountTokenService tokens;
    private final RateLimiter limiter;

    public RegistrationController(RegistrationService registration, AccountTokenService tokens,
                                  RateLimiter limiter) {
        this.registration = registration;
        this.tokens = tokens;
        this.limiter = limiter;
    }

    @GetMapping
    public String show(HttpServletRequest request, HttpServletResponse response, Model model) {
        // Read from the request, not bound to a handler argument: Spring logs argument values at TRACE.
        String token = request.getParameter("token");
        if (blocked(request)) {
            return page(Page.THROTTLED, response, model);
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
        if (mismatch) {
            bindingResult.rejectValue("confirmPassword", "register.password.mismatch");
            return page(Page.FORM, response, model);
        }
        try {
            registration.register(form.getToken(), form.getEmail(), password, locale);
            AnalyticsEvent.REGISTRATION_COMPLETED.flash(redirect);
            return "redirect:/login?registered";
        } catch (RegistrationRejectedException e) {
            if ("token".equals(e.getField())) {
                model.asMap().remove("form");
                return failed(request, Page.INVALID, response, model);
            }
            bindingResult.rejectValue(e.getField(), e.getMessageKey());
            return failed(request, Page.FORM, response, model);
        }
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
        THROTTLED(HttpStatus.TOO_MANY_REQUESTS);

        private final HttpStatus status;

        Page(HttpStatus status) {
            this.status = status;
        }
    }
}
