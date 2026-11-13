package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.admin.RequestDirectory.Filter;
import com.misfinanzas.expensetracker.admin.RequestDirectory.RequestRow;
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

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The "Quiero usarla" requests sent from the public contact form: newest first, as a table with a detail panel.
 * The admin marks a request as answered (and back), sends the person an invitation, and deletes the request once
 * it is no longer needed. {@code GET /admin/requests} takes {@code filter} ({@code all} lists every request; by
 * default only the open ones, not answered and with no accepted invitation), {@code q} (a fragment of the name or
 * the contact) and {@code selected} (a request id; anything that is not an existing request selects nothing, and a
 * request the filter or the search leaves out still opens). The actions post back the same {@code filter} and
 * {@code q} and land on the same request again. Like the rest of {@code /admin/**}, only {@code ROLE_ADMIN}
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
                       @RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "selected", required = false) String selected, Model model) {
        return page(Filter.parse(filter), AdminParams.normalizeQuery(q), AdminParams.parseId(selected), model);
    }

    /** Sends an invitation for a request that has none, or whose invitation expired or was revoked. */
    @PostMapping("/invite")
    public String invite(@CurrentUserId long adminId, @RequestParam("id") long id,
                         @RequestParam(name = "filter", required = false) String filter,
                         @RequestParam(name = "q", required = false) String q, Model model,
                         RedirectAttributes redirect) {
        Filter parsed = Filter.parse(filter);
        String query = AdminParams.normalizeQuery(q);
        Optional<Row> row = requests.find(id);
        if (row.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
            return redirectTo(parsed, query, null, redirect);
        }
        if (!row.get().invitation().canInvite()) {
            redirect.addFlashAttribute("error", "admin.requests.invite.notNeeded");
            return redirectTo(parsed, query, id, redirect);
        }
        ContactRequest request = row.get().request();
        IssuedLink issued = accounts.issueInvitation(adminId, request.getName());
        if (!requests.linkInvitation(id, request.getInvitationId(), issued.id())) {
            // Deleted, or invited from another tab, while this invitation was being created: take it back.
            accounts.revokeInvitation(adminId, issued.id());
            boolean exists = requests.find(id).isPresent();
            redirect.addFlashAttribute("error", exists ? "admin.requests.invite.notNeeded" : "admin.requests.notFound");
            return redirectTo(parsed, query, exists ? id : null, redirect);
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
        return page(parsed, query, id, model);
    }

    @PostMapping("/handled")
    public String toggleHandled(@RequestParam("id") long id,
                                @RequestParam(name = "filter", required = false) String filter,
                                @RequestParam(name = "q", required = false) String q, RedirectAttributes redirect) {
        Filter parsed = Filter.parse(filter);
        String query = AdminParams.normalizeQuery(q);
        Optional<Boolean> handled = requests.toggleHandled(id);
        if (handled.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
            return redirectTo(parsed, query, null, redirect);
        }
        redirect.addFlashAttribute("notice",
                handled.get() ? "admin.requests.handledNotice" : "admin.requests.openNotice");
        return redirectTo(parsed, query, id, redirect);
    }

    @PostMapping("/delete")
    public String delete(@RequestParam("id") long id, @RequestParam(name = "filter", required = false) String filter,
                         @RequestParam(name = "q", required = false) String q, RedirectAttributes redirect) {
        if (requests.delete(id)) {
            redirect.addFlashAttribute("notice", "admin.requests.deletedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
        }
        return redirectTo(Filter.parse(filter), AdminParams.normalizeQuery(q), null, redirect);
    }

    private String page(Filter filter, String query, Long selectedId, Model model) {
        // The counts follow the search, so each number is what its option lists.
        List<Row> open = requests.listOpen().stream().filter(row -> RequestDirectory.matches(row, query)).toList();
        List<Row> all = requests.list(true).stream().filter(row -> RequestDirectory.matches(row, query)).toList();
        model.addAttribute("rows", (filter == Filter.ALL ? all : open).stream().map(RequestRow::of).toList());
        model.addAttribute("openCount", open.size());
        model.addAttribute("allCount", all.size());
        model.addAttribute("filter", filter);
        model.addAttribute("q", query);
        model.addAttribute("links", RequestDirectory.links(filter, query));
        // Only an existing request is selected (any, also one the filter or search leaves out): an unknown id shows
        // the plain list.
        model.addAttribute("selectedRequest", selectedId == null ? null
                : requests.find(selectedId).map(RequestRow::of).orElse(null));
        model.addAttribute("section", "requests");
        return "admin/requests";
    }

    /** Back to the list, keeping the filter, the search and the request the admin was looking at. */
    private static String redirectTo(Filter filter, String query, Long selectedId, RedirectAttributes redirect) {
        return AdminParams.redirect(RequestDirectory.PATH, filter.param(), query, selectedId, redirect);
    }
}
