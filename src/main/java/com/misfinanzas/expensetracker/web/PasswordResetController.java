package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.service.PasswordChangedNoticeService;
import com.misfinanzas.expensetracker.service.PasswordRejectedException;
import com.misfinanzas.expensetracker.service.PasswordResetService;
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

import java.time.Duration;
import java.util.Locale;

/**
 * Redemption of an admin-issued password-reset link. {@code GET /reset?token=...} only checks the
 * link (read-only) and renders the form with the token in a hidden field; {@code POST /reset}
 * redeems it and tells the account, by email, that its password changed. Nobody is signed in afterwards: the user
 * is sent to the login page.
 *
 * <p>Failed attempts are throttled per remote address ({@value #ATTEMPT_LIMIT} per 15 minutes); valid
 * visits and successful resets never count. Invalid, used, revoked and expired links are
 * indistinguishable. Neither the token nor a password is ever logged or echoed.
 */
@Controller
@RequestMapping("/reset")
public class PasswordResetController {

    static final int ATTEMPT_LIMIT = 20;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final PasswordResetService reset;
    private final RateLimiter limiter;
    private final PasswordChangedNoticeService passwordChangedNotice;

    public PasswordResetController(PasswordResetService reset, RateLimiter limiter,
                                   PasswordChangedNoticeService passwordChangedNotice) {
        this.reset = reset;
        this.limiter = limiter;
        this.passwordChangedNotice = passwordChangedNotice;
    }

    @GetMapping
    public String show(HttpServletRequest request, HttpServletResponse response, Model model) {
        // Read from the request, not bound to a handler argument: Spring logs argument values at TRACE.
        String token = request.getParameter("token");
        if (blocked(request)) {
            return page(Page.THROTTLED, response, model);
        }
        if (!reset.isRedeemable(token)) {
            return failed(request, Page.INVALID, response, model);
        }
        ResetForm form = new ResetForm();
        form.setToken(token);
        model.addAttribute("form", form);
        withAccountEmail(model, token);
        return page(Page.FORM, response, model);
    }

    @PostMapping
    public String redeem(@ModelAttribute("form") ResetForm form, BindingResult bindingResult,
                         HttpServletRequest request, HttpServletResponse response, Locale locale, Model model) {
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
            long userId = reset.reset(form.getToken(), password);
            passwordChangedNotice.notifyChanged(userId, locale);
            return "redirect:/login?reset";
        } catch (PasswordRejectedException e) {
            if ("token".equals(e.getField())) {
                model.asMap().remove("form");
                return failed(request, Page.INVALID, response, model);
            }
            bindingResult.rejectValue("password", e.getMessageKey());
            withAccountEmail(model, form.getToken());
            return failed(request, Page.FORM, response, model);
        }
    }

    /** Only for a link that is still usable: whoever holds it may already set that account's password. */
    private void withAccountEmail(Model model, String token) {
        reset.accountEmail(token).ifPresent(email -> model.addAttribute("accountEmail", email));
    }

    private static String key(HttpServletRequest request) {
        return "reset:" + request.getRemoteAddr();
    }

    /** True when this address has used up its failed attempts; nothing is counted here. */
    private boolean blocked(HttpServletRequest request) {
        return limiter.isBlocked(key(request), ATTEMPT_LIMIT, WINDOW);
    }

    /** Counts one failed attempt atomically; the attempt that reaches the limit is answered 429 as well. */
    private String failed(HttpServletRequest request, Page page, HttpServletResponse response, Model model) {
        if (!limiter.tryAcquire(key(request), ATTEMPT_LIMIT, WINDOW)) {
            return page(Page.THROTTLED, response, model);
        }
        return page(page, response, model);
    }

    private static String page(Page page, HttpServletResponse response, Model model) {
        response.setStatus(page.status.value());
        model.addAttribute("page", page.name());
        return "reset";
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
