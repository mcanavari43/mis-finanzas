package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.service.EmailVerificationService;
import com.misfinanzas.expensetracker.service.EmailVerificationService.Outcome;
import com.misfinanzas.expensetracker.service.EmailVerificationService.ResendOutcome;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Duration;
import java.util.Locale;

/**
 * The email-verification link and its resend button (issue #183).
 *
 * <p>{@code GET /verify-email?token=...} is public and redeems the link at once: it only proves that whoever opens
 * it can read that mailbox, so a mail scanner opening it first does no harm (the page then says the address is
 * already verified). Unknown links are throttled per remote address like reset links ({@value #ATTEMPT_LIMIT} per
 * 15 minutes); an expired one says so and points to the resend button.
 *
 * <p>{@code POST /verify-email/resend} needs a signed-in account and CSRF; its limit lives in the service.
 */
@Controller
public class EmailVerificationController {

    static final String RESEND_PATH = EmailVerificationService.VERIFY_PATH + "/resend";
    static final int ATTEMPT_LIMIT = 20;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final EmailVerificationService verification;
    private final RateLimiter limiter;

    public EmailVerificationController(EmailVerificationService verification, RateLimiter limiter) {
        this.verification = verification;
        this.limiter = limiter;
    }

    @GetMapping(EmailVerificationService.VERIFY_PATH)
    public String verify(HttpServletRequest request, HttpServletResponse response, Model model) {
        // Read from the request, not bound to a handler argument: Spring logs argument values at TRACE.
        String token = request.getParameter("token");
        String key = "verify:" + request.getRemoteAddr();
        if (limiter.isBlocked(key, ATTEMPT_LIMIT, WINDOW)) {
            return page("THROTTLED", HttpStatus.TOO_MANY_REQUESTS, response, model);
        }
        Outcome outcome = verification.verify(token);
        return switch (outcome) {
            case VERIFIED, ALREADY_VERIFIED -> page(outcome.name(), HttpStatus.OK, response, model);
            case EXPIRED -> page(outcome.name(), HttpStatus.GONE, response, model);
            case INVALID -> limiter.tryAcquire(key, ATTEMPT_LIMIT, WINDOW)
                    ? page(outcome.name(), HttpStatus.NOT_FOUND, response, model)
                    : page("THROTTLED", HttpStatus.TOO_MANY_REQUESTS, response, model);
        };
    }

    /** Sends another link and returns to the page the banner was on (the dashboard unless it was settings). */
    @PostMapping(RESEND_PATH)
    public String resend(@CurrentUserId long userId, @RequestParam(name = "from", required = false) String from,
                         Locale locale, RedirectAttributes redirect) {
        ResendOutcome outcome = verification.resend(userId, locale);
        redirect.addFlashAttribute("verifyResend", outcome.name());
        return "settings".equals(from) ? "redirect:/settings" : "redirect:/dashboard";
    }

    private static String page(String page, HttpStatus status, HttpServletResponse response, Model model) {
        response.setStatus(status.value());
        model.addAttribute("page", page);
        return "verify-email";
    }
}
