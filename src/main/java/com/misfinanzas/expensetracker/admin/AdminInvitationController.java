package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.domain.ContactAddress;
import com.misfinanzas.expensetracker.service.InvitationEmailService;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SlidingWindowRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Creates, lists and revokes invitations. The invitation link is rendered in the response of the POST
 * that creates it and nowhere else: never in a redirect, a flash attribute or a URL, and never again
 * from the list (the database holds only a hash). The one way it leaves again is the "send by email" form of that
 * card, which posts it back.
 */
@Controller
@RequestMapping("/admin/invitations")
public class AdminInvitationController {

    static final int MAX_LABEL_LENGTH = 100;
    static final int EMAIL_LIMIT = 10;
    static final Duration EMAIL_WINDOW = Duration.ofHours(1);
    /** The languages an invitation email is written in; anything else is Spanish. */
    private static final Set<String> EMAIL_LANGUAGES = Set.of("es", "it");

    private static final String INVITATIONS = "redirect:/admin/invitations";

    private final AdminAccountService accounts;
    private final InvitationEmailService invitationEmails;
    /** Sends per admin, in memory: a mistaken or hijacked admin session cannot turn the panel into a mail cannon. */
    private final RateLimiter sendLimiter;

    public AdminInvitationController(AdminAccountService accounts, InvitationEmailService invitationEmails,
                                     Clock clock) {
        this.accounts = accounts;
        this.invitationEmails = invitationEmails;
        this.sendLimiter = new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
    }

    @GetMapping
    public String list(Model model) {
        return page(model);
    }

    @PostMapping
    public String create(@CurrentUserId long adminId, @RequestParam(name = "label", required = false) String label,
                         Model model, HttpServletResponse response) {
        if (label != null && label.strip().length() > MAX_LABEL_LENGTH) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("error", "admin.invitations.labelTooLong");
            return page(model);
        }
        model.addAttribute("issued", accounts.issueInvitation(adminId, label));
        return page(model);
    }

    @PostMapping("/revoke")
    public String revoke(@CurrentUserId long adminId, @RequestParam("id") long id, RedirectAttributes redirect) {
        if (accounts.revokeInvitation(adminId, id)) {
            redirect.addFlashAttribute("notice", "admin.invitations.revokedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.invitations.notPending");
        }
        return INVITATIONS;
    }

    /**
     * Replaces a pending invitation by a new link with the same note. Like {@link #create}, the new link is
     * rendered in this response only (no redirect, no flash). An invitation that is no longer pending gets
     * the same flash as a revoke.
     */
    @PostMapping("/regenerate")
    public String regenerate(@CurrentUserId long adminId, @RequestParam("id") long id, Model model,
                             RedirectAttributes redirect) {
        Optional<IssuedLink> issued = accounts.regenerateInvitation(adminId, id);
        if (issued.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.invitations.notPending");
            return INVITATIONS;
        }
        model.addAttribute("issued", issued.get());
        return page(model);
    }

    /**
     * The page reports a click on the WhatsApp, mail or share button of the link card (app.js, fire and forget,
     * with the CSRF token of the page). Only the invitation's id and the channel travel: never the token or the link.
     * 400 for an unknown channel, 404 for an unknown invitation, 409 for one that is no longer pending (used,
     * revoked or expired), 204 when recorded.
     */
    @PostMapping("/{id}/shared")
    public ResponseEntity<Void> shared(@CurrentUserId long adminId, @PathVariable("id") long id,
                                       @RequestParam(name = "ch", required = false) String channel) {
        Optional<ShareChannel> parsed = ShareChannel.parse(channel);
        if (parsed.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        return switch (accounts.recordInvitationShared(adminId, id, parsed.get())) {
            case RECORDED -> ResponseEntity.noContent().build();
            case NOT_FOUND -> ResponseEntity.notFound().build();
            case NOT_PENDING -> ResponseEntity.status(HttpStatus.CONFLICT).build();
        };
    }

    /**
     * "Enviar por mail": emails the link the admin is looking at to the address they typed (or the one the contact
     * request holds). The link comes back in the form because it exists nowhere else; it is accepted only when it is
     * the register link of this very pending invitation (no second token is created). The card is rendered again
     * in the answer, with the result: sent, or could not be sent (without saying why). Like every share, a send is
     * recorded in the activity log, by invitation id and channel only. Each admin may send {@value #EMAIL_LIMIT} an
 * hour; beyond that the card comes back with a message. The link and the address are read from the
     * request, not bound to handler arguments: Spring logs argument values at TRACE.
     */
    @PostMapping("/{id}/email")
    public String email(@CurrentUserId long adminId, @PathVariable("id") long id, HttpServletRequest request,
                        HttpServletResponse response, Model model, RedirectAttributes redirect) {
        if (!invitationEmails.enabled()) {
            redirect.addFlashAttribute("error", "admin.invitations.email.unavailable");
            return INVITATIONS;
        }
        Optional<IssuedLink> issued = accounts.pendingInvitationLink(id, request.getParameter("link"));
        if (issued.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.invitations.notPending");
            return INVITATIONS;
        }
        String language = request.getParameter("lang");
        language = language == null ? "" : language.strip().toLowerCase(Locale.ROOT);
        Locale written = Locale.forLanguageTag(EMAIL_LANGUAGES.contains(language) ? language : "es");
        model.addAttribute("issued", issued.get());
        model.addAttribute("issuedLanguage", written.getLanguage());
        Optional<String> address = ContactAddress.wholeEmail(request.getParameter("to"));
        if (address.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("error", "admin.invitations.email.invalid");
            return page(model);
        }
        model.addAttribute("issuedEmailTo", address.get());
        if (!sendLimiter.tryAcquire("invitation-email:" + adminId, EMAIL_LIMIT, EMAIL_WINDOW)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            model.addAttribute("error", "admin.invitations.email.throttled");
            return page(model);
        }
        if (invitationEmails.send(address.get(), issued.get().url(), issued.get().expiresAt(), written)) {
            accounts.recordInvitationShared(adminId, id, ShareChannel.EMAIL);
            model.addAttribute("notice", "admin.invitations.email.sentNotice");
        } else {
            response.setStatus(HttpStatus.BAD_GATEWAY.value());
            model.addAttribute("error", "admin.invitations.email.failed");
        }
        return page(model);
    }

    private String page(Model model) {
        model.addAttribute("invitations", accounts.pendingInvitations());
        model.addAttribute("section", "invitations");
        return "admin/invitations";
    }
}
