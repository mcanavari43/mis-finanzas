package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * The public "Quiero usarla" page: a short form whose answers the owner reads and replies to personally.
 * Public on the production chain (SecurityConfig); absent in the demo, which has no landing page.
 *
 * <p>Anti-spam, with no captcha and no third party:
 * <ul>
 *   <li>a honeypot field hidden by CSS: when it is filled, the visitor is shown the usual thank-you and
 *       nothing is stored;</li>
 *   <li>a minimum fill time: the GET stores the render instant in the session (the page has one anyway, for
 *       CSRF), and a POST that comes sooner than {@code app.contact.min-fill-seconds} after it, or with no
 *       render instant at all (a direct POST), is treated like the honeypot;</li>
 *   <li>{@value #SUBMIT_LIMIT} stored requests per hour per client address, with the same address and the same
 *       in-memory counter as the login throttle (behind nginx, the forwarded address). Over the limit the form
 *       is shown again with a friendly message and nothing is stored. No address is ever stored.</li>
 * </ul>
 * The form is POST/redirect/GET: success redirects to {@code /contacto?sent}.
 */
@Controller
@Profile("!demo")
@RequestMapping(ContactController.PATH)
public class ContactController {

    /** Exactly this path is public; it is linked from the landing page and the privacy notice. */
    public static final String PATH = "/contacto";

    static final int SUBMIT_LIMIT = 5;
    static final Duration WINDOW = Duration.ofHours(1);
    static final String RENDERED_AT = ContactController.class.getName() + ".renderedAt";

    private static final Logger log = LoggerFactory.getLogger(ContactController.class);
    private static final String SENT = "redirect:" + PATH + "?sent";

    private final ContactRequestService requests;
    private final RateLimiter limiter;
    private final Clock clock;
    private final Duration minFillTime;

    public ContactController(ContactRequestService requests, RateLimiter limiter, Clock clock,
                             @Value("${app.contact.min-fill-seconds:3}") long minFillSeconds) {
        if (minFillSeconds < 0) {
            throw new IllegalStateException("app.contact.min-fill-seconds must not be negative");
        }
        this.requests = requests;
        this.limiter = limiter;
        this.clock = clock;
        this.minFillTime = Duration.ofSeconds(minFillSeconds);
    }

    @GetMapping
    public String show(@RequestParam(name = "sent", required = false) String sent, HttpSession session,
                       Model model) {
        if (sent != null) {
            model.addAttribute("sent", true);
            return page(model);
        }
        session.setAttribute(RENDERED_AT, clock.instant());
        model.addAttribute("form", new ContactForm());
        return page(model);
    }

    @PostMapping
    public String submit(@ModelAttribute("form") ContactForm form, BindingResult bindingResult,
                         HttpServletRequest request, HttpServletResponse response, Locale locale, Model model) {
        if (form.isHoneypotFilled()) {
            log.info("Contact form: dropped a submission that filled the honeypot field");
            return SENT;
        }
        if (!filledInLongEnough(request)) {
            log.info("Contact form: dropped a submission sent too fast or without loading the form");
            return SENT;
        }
        form.validate(bindingResult);
        if (bindingResult.hasErrors()) {
            return page(model);
        }
        if (!limiter.tryAcquire(key(request), SUBMIT_LIMIT, WINDOW)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            model.addAttribute("throttled", true);
            return page(model);
        }
        requests.submit(form.toSubmission(), locale);
        return SENT;
    }

    /** True when this session loaded the form at least the minimum fill time ago. */
    private boolean filledInLongEnough(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(RENDERED_AT) instanceof Instant renderedAt)) {
            return false;
        }
        return !clock.instant().isBefore(renderedAt.plus(minFillTime));
    }

    private static String key(HttpServletRequest request) {
        return "contact:" + request.getRemoteAddr();
    }

    private static String page(Model model) {
        model.addAttribute("methods", ContactMethod.values());
        return "contact";
    }
}
