package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.InvitationView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.admin.InvitationDirectory.Filter;
import com.misfinanzas.expensetracker.admin.InvitationDirectory.InvitationRow;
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
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The admin's Invitations screen: a table of invitations with the detail panel of the selected one, where a pending
 * invitation is regenerated or revoked; with nothing selected the panel holds the form that creates one.
 * {@code GET /admin/invitations} takes {@code filter} ({@code all} adds the accepted, expired and revoked ones to the
 * pending ones listed by default), {@code q} (a fragment of the private note) and {@code selected} (an invitation id;
 * anything that is not an invitation selects nothing, and one the filter or search leaves out still opens).
 *
 * <p>The invitation link is rendered in the response of the POST that creates it, inside that invitation's detail
 * panel, and nowhere else: never in a redirect, a flash attribute or a URL, and never again from the list (the
 * database holds only a hash). The one way it leaves again is the "send by email" form of that card, which posts it
 * back.
 */
@Controller
@RequestMapping("/admin/invitations")
public class AdminInvitationController {

    static final int MAX_LABEL_LENGTH = 100;
    static final int EMAIL_LIMIT = 10;
    static final Duration EMAIL_WINDOW = Duration.ofHours(1);
    /** The languages an invitation email is written in; anything else is Spanish. */
    private static final Set<String> EMAIL_LANGUAGES = Set.of("es", "it");

    private final AdminAccountService accounts;
    private final Clock clock;
    private final InvitationEmailService invitationEmails;
    /** Sends per admin, in memory: a mistaken or hijacked admin session cannot turn the panel into a mail cannon. */
    private final RateLimiter sendLimiter;

    public AdminInvitationController(AdminAccountService accounts, InvitationEmailService invitationEmails,
                                     Clock clock) {
        this.accounts = accounts;
        this.invitationEmails = invitationEmails;
        this.clock = clock;
        this.sendLimiter = new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
    }

    @GetMapping
    public String list(@RequestParam(name = "filter", required = false) String filter,
                       @RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "selected", required = false) String selected, Model model) {
        return page(Filter.parse(filter), AdminParams.normalizeQuery(q), AdminParams.parseId(selected), model);
    }

    /** Creates an invitation and answers with the page that shows its link in the new invitation's detail. */
    @PostMapping
    public String create(@CurrentUserId long adminId, @RequestParam(name = "label", required = false) String label,
                         @RequestParam(name = "filter", required = false) String filter,
                         @RequestParam(name = "q", required = false) String q, Model model,
                         HttpServletResponse response) {
        Filter parsed = Filter.parse(filter);
        String query = AdminParams.normalizeQuery(q);
        if (label != null && label.strip().length() > MAX_LABEL_LENGTH) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("error", "admin.invitations.labelTooLong");
            return page(parsed, query, null, model);
        }
        return withIssued(accounts.issueInvitation(adminId, label), parsed, query, model);
    }

    /** Revokes a pending invitation and lands on it again, now revoked. */
    @PostMapping("/revoke")
    public String revoke(@CurrentUserId long adminId, @RequestParam("id") long id,
                         @RequestParam(name = "filter", required = false) String filter,
                         @RequestParam(name = "q", required = false) String q, RedirectAttributes redirect) {
        boolean revoked = accounts.revokeInvitation(adminId, id);
        if (revoked) {
            redirect.addFlashAttribute("notice", "admin.invitations.revokedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.invitations.notPending");
        }
        return redirectTo(filter, q, revoked ? id : null, redirect);
    }

    /**
     * Replaces a pending invitation by a new link with the same note. Like {@link #create}, the new link is
     * rendered in this response only (no redirect, no flash), in the new invitation's detail. An invitation that
     * is no longer pending gets the same flash as a revoke.
     */
    @PostMapping("/regenerate")
    public String regenerate(@CurrentUserId long adminId, @RequestParam("id") long id,
                             @RequestParam(name = "filter", required = false) String filter,
                             @RequestParam(name = "q", required = false) String q, Model model,
                             RedirectAttributes redirect) {
        Optional<IssuedLink> issued = accounts.regenerateInvitation(adminId, id);
        if (issued.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.invitations.notPending");
            return redirectTo(filter, q, null, redirect);
        }
        return withIssued(issued.get(), Filter.parse(filter), AdminParams.normalizeQuery(q), model);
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
     * request, not bound to handler arguments: Spring logs argument values at TRACE. Like every action here, the
     * answer keeps the posted {@code filter} and {@code q}.
     */
    @PostMapping("/{id}/email")
    public String email(@CurrentUserId long adminId, @PathVariable("id") long id,
                        @RequestParam(name = "filter", required = false) String filter,
                        @RequestParam(name = "q", required = false) String q, HttpServletRequest request,
                        HttpServletResponse response, Model model, RedirectAttributes redirect) {
        if (!invitationEmails.enabled()) {
            redirect.addFlashAttribute("error", "admin.invitations.email.unavailable");
            return redirectTo(filter, q, null, redirect);
        }
        Optional<IssuedLink> issued = accounts.pendingInvitationLink(id, request.getParameter("link"));
        if (issued.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.invitations.notPending");
            return redirectTo(filter, q, null, redirect);
        }
        Filter parsed = Filter.parse(filter);
        String query = AdminParams.normalizeQuery(q);
        String language = request.getParameter("lang");
        language = language == null ? "" : language.strip().toLowerCase(Locale.ROOT);
        Locale written = Locale.forLanguageTag(EMAIL_LANGUAGES.contains(language) ? language : "es");
        model.addAttribute("issued", issued.get());
        model.addAttribute("issuedFor", id);
        model.addAttribute("issuedLanguage", written.getLanguage());
        Optional<String> address = ContactAddress.wholeEmail(request.getParameter("to"));
        if (address.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("error", "admin.invitations.email.invalid");
            return page(parsed, query, id, model);
        }
        model.addAttribute("issuedEmailTo", address.get());
        if (!sendLimiter.tryAcquire("invitation-email:" + adminId, EMAIL_LIMIT, EMAIL_WINDOW)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            model.addAttribute("error", "admin.invitations.email.throttled");
            return page(parsed, query, id, model);
        }
        if (invitationEmails.send(address.get(), issued.get().url(), issued.get().expiresAt(), written)) {
            accounts.recordInvitationShared(adminId, id, ShareChannel.EMAIL);
            model.addAttribute("notice", "admin.invitations.email.sentNotice");
        } else {
            response.setStatus(HttpStatus.BAD_GATEWAY.value());
            model.addAttribute("error", "admin.invitations.email.failed");
        }
        return page(parsed, query, id, model);
    }

    private String withIssued(IssuedLink issued, Filter filter, String query, Model model) {
        model.addAttribute("issued", issued);
        model.addAttribute("issuedFor", issued.id());
        return page(filter, query, issued.id(), model);
    }

    private String page(Filter filter, String query, Long selectedId, Model model) {
        Instant now = clock.instant();
        // The counts follow the search, so each number is what its option lists.
        List<InvitationView> pending = accounts.pendingInvitations().stream()
                .filter(invitation -> InvitationDirectory.matches(invitation, query)).toList();
        List<InvitationView> all = accounts.recentInvitations().stream()
                .filter(invitation -> InvitationDirectory.matches(invitation, query)).toList();
        model.addAttribute("rows", (filter == Filter.ALL ? all : pending).stream()
                .map(invitation -> InvitationRow.of(invitation, now)).toList());
        model.addAttribute("pendingCount", pending.size());
        model.addAttribute("allCount", all.size());
        model.addAttribute("filter", filter);
        model.addAttribute("q", query);
        model.addAttribute("links", InvitationDirectory.links(filter, query));
        // Any invitation may be selected, also one the filter or the search leaves out (just revoked, say).
        model.addAttribute("selectedInvitation", selectedId == null ? null
                : accounts.invitation(selectedId).map(invitation -> InvitationRow.of(invitation, now)).orElse(null));
        model.addAttribute("section", "invitations");
        return "admin/invitations";
    }

    /** Back to the list, keeping the filter, the search and the invitation the admin was looking at. */
    private static String redirectTo(String filter, String q, Long selectedId, RedirectAttributes redirect) {
        return AdminParams.redirect(InvitationDirectory.PATH, Filter.parse(filter).param(),
                AdminParams.normalizeQuery(q), selectedId, redirect);
    }
}
