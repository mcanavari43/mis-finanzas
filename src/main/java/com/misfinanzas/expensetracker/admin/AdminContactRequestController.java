package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.ContactRequestService.Row;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;
import java.util.Optional;

/**
 * The "Quiero usarla" requests sent from the public contact form: newest first, as a list with a detail panel.
 * The admin marks a request as answered (and back), sends the person an invitation, and deletes the request once
 * it is no longer needed. {@code ?filter=all} lists every request; by default only the open ones (not answered,
 * no accepted invitation) are listed. {@code ?selected=<id>} opens one request's detail; an id that is not a
 * number or matches no request selects nothing. Like the rest of {@code /admin/**}, only {@code ROLE_ADMIN}
 * reaches it (everyone else gets 404).
 *
 * <p>"Invitar" issues an ordinary invitation (same lifetime, audit entry and pending list as the Invitations
 * tab) with the person's name as its note, and links it to the request. Like there, the link is rendered in
 * the response of that POST only, together with a WhatsApp link to the person's number and a {@code mailto:}
 * link to their address when the contact holds one, both written in the language the person used. When the
 * person chose a channel on the form, only that channel's link is built; requests from before the choice
 * existed (no channel) keep the detection on their free text.
 */
@Controller
@RequestMapping("/admin/requests")
public class AdminContactRequestController {

    private static final String REQUESTS = "/admin/requests";
    private static final String FILTER_ALL = "all";

    private final ContactRequestService requests;
    private final AdminAccountService accounts;
    private final MessageSource messages;

    public AdminContactRequestController(ContactRequestService requests, AdminAccountService accounts,
                                         MessageSource messages) {
        this.requests = requests;
        this.accounts = accounts;
        this.messages = messages;
    }

    @GetMapping
    public String list(@RequestParam(name = "filter", required = false) String filter,
                       @RequestParam(name = "selected", required = false) String selected, Model model) {
        return page(FILTER_ALL.equals(filter), parseId(selected), model);
    }

    /** Sends an invitation for a request that has none, or whose invitation expired or was revoked. */
    @PostMapping("/invite")
    public String invite(@CurrentUserId long adminId, @RequestParam("id") long id,
                         @RequestParam(name = "filter", required = false) String filter, Model model,
                         RedirectAttributes redirect) {
        boolean all = FILTER_ALL.equals(filter);
        Optional<Row> row = requests.find(id);
        if (row.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
            return redirectTo(all, null);
        }
        if (!row.get().invitation().canInvite()) {
            redirect.addFlashAttribute("error", "admin.requests.invite.notNeeded");
            return redirectTo(all, id);
        }
        ContactRequest request = row.get().request();
        IssuedLink issued = accounts.issueInvitation(adminId, request.getName());
        if (!requests.linkInvitation(id, request.getInvitationId(), issued.id())) {
            // Deleted, or invited from another tab, while this invitation was being created: take it back.
            accounts.revokeInvitation(adminId, issued.id());
            boolean exists = requests.find(id).isPresent();
            redirect.addFlashAttribute("error", exists ? "admin.requests.invite.notNeeded" : "admin.requests.notFound");
            return redirectTo(all, exists ? id : null);
        }

        Locale language = Locale.forLanguageTag(request.getLocale());
        String text = messages.getMessage("admin.issued.share.invitation", new Object[] {issued.url()}, language);
        String subject = messages.getMessage("admin.requests.invite.mailSubject", null, language);
        model.addAttribute("issued", issued);
        model.addAttribute("issuedFor", id);
        model.addAttribute("issuedShareText", text);
        model.addAttribute("issuedLanguage", language.getLanguage());
        // The address the person left, when it has one, for the "send by mail" form of the card.
        model.addAttribute("issuedEmailTo", InvitationShareLinks.email(request.getContact()).orElse(null));
        // The chosen channel gets its link only; an older request (no channel) gets whatever its text holds.
        ContactChannel channel = request.getContactChannel();
        model.addAttribute("issuedChannel", channel == null ? null : channel.name());
        if (channel != ContactChannel.EMAIL) {
            model.addAttribute("issuedWhatsApp", InvitationShareLinks.whatsApp(request.getContact(), text));
            // Who the links go to, shown next to them so the admin sees the recipient before sending.
            model.addAttribute("issuedWhatsAppTo", InvitationShareLinks.phoneDigits(request.getContact())
                    .map(digits -> "+" + digits).orElse(null));
        }
        if (channel != ContactChannel.WHATSAPP) {
            model.addAttribute("issuedMailto", InvitationShareLinks.mailto(request.getContact(), subject, text)
                    .orElse(null));
            model.addAttribute("issuedMailtoTo", InvitationShareLinks.email(request.getContact()).orElse(null));
        }
        model.addAttribute("notice", "admin.requests.invite.issuedNotice");
        // The detail of the invited request stays open, now with its countdown and the link.
        return page(all, id, model);
    }

    @PostMapping("/handled")
    public String toggleHandled(@RequestParam("id") long id,
                                @RequestParam(name = "filter", required = false) String filter,
                                RedirectAttributes redirect) {
        boolean all = FILTER_ALL.equals(filter);
        Optional<Boolean> handled = requests.toggleHandled(id);
        if (handled.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
            return redirectTo(all, null);
        }
        redirect.addFlashAttribute("notice",
                handled.get() ? "admin.requests.handledNotice" : "admin.requests.openNotice");
        return redirectTo(all, id);
    }

    @PostMapping("/delete")
    public String delete(@RequestParam("id") long id, @RequestParam(name = "filter", required = false) String filter,
                         RedirectAttributes redirect) {
        if (requests.delete(id)) {
            redirect.addFlashAttribute("notice", "admin.requests.deletedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
        }
        return redirectTo(FILTER_ALL.equals(filter), null);
    }

    private String page(boolean all, Long selectedId, Model model) {
        model.addAttribute("rows", all ? requests.list(true) : requests.listOpen());
        model.addAttribute("showAllRequests", all);
        // Only an existing request is selected: an unknown id shows the plain list.
        model.addAttribute("selectedRequest", selectedId == null ? null : requests.find(selectedId).orElse(null));
        model.addAttribute("section", "requests");
        return "admin/requests";
    }

    /** The id in {@code ?selected=}, or null when it is missing, not a number or not positive. */
    private static Long parseId(String value) {
        if (value == null) {
            return null;
        }
        try {
            long id = Long.parseLong(value.strip());
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Back to the list, keeping the filter and the request the admin was looking at. */
    private static String redirectTo(boolean all, Long selectedId) {
        StringBuilder url = new StringBuilder("redirect:").append(REQUESTS);
        String separator = "?";
        if (all) {
            url.append(separator).append("filter=").append(FILTER_ALL);
            separator = "&";
        }
        if (selectedId != null) {
            url.append(separator).append("selected=").append(selectedId);
        }
        return url.toString();
    }
}
