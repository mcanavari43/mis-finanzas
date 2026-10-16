package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SlidingWindowRateLimiter;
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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The public "Quiero usarla" page: a short form whose answers the owner reads and replies to personally.
 * Public on the production chain (SecurityConfig); absent in the demo, which has no landing page. The
 * thank-you page after a submission is {@link ContactSentController}.
 *
 * <p>Anti-spam, with no captcha and no third party:
 * <ul>
 *   <li>a honeypot field hidden by CSS: when it is filled, the visitor is shown the usual thank-you and
 *       nothing is stored;</li>
 *   <li>a minimum fill time: the GET stores the render instant in the session (the page has one anyway, for
 *       CSRF), and a POST that comes sooner than {@code app.contact.min-fill-seconds} after it is treated like
 *       the honeypot. A POST with no render instant (the session expired, cookies are blocked, or the form
 *       was never loaded) is not thrown away: the form comes back with the answers and a note asking to send
 *       it again. Each render instant serves one submission;</li>
 *   <li>{@value #SUBMIT_LIMIT} stored requests per hour per client address (behind nginx, the forwarded
 *       address; IPv6 by its /64 prefix, which one household or phone usually owns whole). The counters
 *       live in this controller's own in-memory limiter, so contact traffic can never push the login,
 *       registration or reset counters out. Over the limit the form comes back with a friendly message and
 *       nothing is stored. No address is ever stored.</li>
 * </ul>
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
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*(%.*)?");

    private final ContactRequestService requests;
    private final RateLimiter limiter;
    private final Clock clock;
    private final Duration minFillTime;

    public ContactController(ContactRequestService requests, Clock clock,
                             @Value("${app.contact.min-fill-seconds:3}") long minFillSeconds) {
        if (minFillSeconds < 0) {
            throw new IllegalStateException("app.contact.min-fill-seconds must not be negative");
        }
        this.requests = requests;
        this.limiter = new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
        this.clock = clock;
        this.minFillTime = Duration.ofSeconds(minFillSeconds);
    }

    @GetMapping
    public String show(HttpServletRequest request, Model model) {
        request.getSession().setAttribute(RENDERED_AT, clock.instant());
        model.addAttribute("form", new ContactForm());
        return page(model);
    }

    @PostMapping
    public String submit(@ModelAttribute("form") ContactForm form, BindingResult bindingResult,
                         HttpServletRequest request, HttpServletResponse response, Locale locale, Model model) {
        HttpSession session = request.getSession(false);
        Instant renderedAt = session != null && session.getAttribute(RENDERED_AT) instanceof Instant at ? at : null;
        if (form.isHoneypotFilled()) {
            log.info("Contact form: dropped a submission that filled the honeypot field");
            forgetRender(session);
            return SENT;
        }
        if (renderedAt == null) {
            // Most likely an expired session: keep what the person wrote and ask them to send it again.
            request.getSession().setAttribute(RENDERED_AT, clock.instant());
            model.addAttribute("expired", true);
            return page(model);
        }
        if (clock.instant().isBefore(renderedAt.plus(minFillTime))) {
            log.info("Contact form: dropped a submission sent faster than a person can fill the form");
            return SENT;
        }
        form.validate(bindingResult);
        if (bindingResult.hasErrors()) {
            return page(model);
        }
        if (!limiter.tryAcquire(clientKey(request.getRemoteAddr()), SUBMIT_LIMIT, WINDOW)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            model.addAttribute("throttled", true);
            return page(model);
        }
        requests.submit(form.toSubmission(), locale);
        forgetRender(session);
        return SENT;
    }

    /**
     * The limiter key for a client address: an IPv4 address as is, an IPv6 address by its /64 prefix (the
     * rest of the address is usually chosen freely by the device, so it would be a new key per request).
     */
    static String clientKey(String address) {
        if (address != null && IPV6.matcher(address).matches()) {
            String literal = address.contains("%") ? address.substring(0, address.indexOf('%')) : address;
            try {
                byte[] bytes = InetAddress.getByName(literal).getAddress(); // a literal: no DNS lookup
                if (bytes.length == 16) {
                    return "contact:" + HexFormat.of().formatHex(bytes, 0, 8) + "::/64";
                }
            } catch (UnknownHostException e) {
                // Not a valid literal after all: fall back to the address as given.
            }
        }
        return "contact:" + address;
    }

    private static void forgetRender(HttpSession session) {
        if (session != null) {
            session.removeAttribute(RENDERED_AT);
        }
    }

    private static String page(Model model) {
        model.addAttribute("methods", ContactMethod.values());
        return "contact";
    }
}
