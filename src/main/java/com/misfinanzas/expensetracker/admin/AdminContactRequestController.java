package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.ContactRequestService.Row;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Profile;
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
 * The "Quiero usarla" requests sent from the public contact form: newest first, with every answer. The admin
 * marks a request as answered (and back), sends the person an invitation, and deletes the request once it is
 * no longer needed. Requests whose invitation was accepted are hidden unless {@code ?all} is given. Like the
 * rest of {@code /admin/**}, only {@code ROLE_ADMIN} reaches it (everyone else gets 404); absent in the demo.
 *
 * <p>"Invitar" issues an ordinary invitation (same lifetime, audit entry and pending list as the Invitations
 * tab) with the person's name as its note, and links it to the request. Like there, the link is rendered in
 * the response of that POST only, together with a WhatsApp link to the person's number and a {@code mailto:}
 * link to their address when the contact holds one, both written in the language the person used. When the
 * person chose a channel on the form, only that channel's link is built; requests from before the choice
 * existed (no channel) keep the detection on their free text.
 */
@Controller
@Profile("!demo")
@RequestMapping("/admin/requests")
public class AdminContactRequestController {

    private static final String REQUESTS = "redirect:/admin/requests";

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
    public String list(@RequestParam(name = "all", required = false) String all, Model model) {
        return page(all != null, model);
    }

    /** Sends an invitation for a request that has none, or whose invitation expired or was revoked. */
    @PostMapping("/invite")
    public String invite(@CurrentUserId long adminId, @RequestParam("id") long id, Model model,
                         RedirectAttributes redirect) {
        Optional<Row> row = requests.find(id);
        if (row.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
            return REQUESTS;
        }
        if (!row.get().invitation().canInvite()) {
            redirect.addFlashAttribute("error", "admin.requests.invite.notNeeded");
            return REQUESTS;
        }
        ContactRequest request = row.get().request();
        IssuedLink issued = accounts.issueInvitation(adminId, request.getName());
        if (!requests.linkInvitation(id, request.getInvitationId(), issued.id())) {
            // Deleted, or invited from another tab, while this invitation was being created: take it back.
            accounts.revokeInvitation(adminId, issued.id());
            redirect.addFlashAttribute("error", requests.find(id).isPresent()
                    ? "admin.requests.invite.notNeeded" : "admin.requests.notFound");
            return REQUESTS;
        }

        Locale language = Locale.forLanguageTag(request.getLocale());
        String text = messages.getMessage("admin.issued.share.invitation", new Object[] {issued.url()}, language);
        String subject = messages.getMessage("admin.requests.invite.mailSubject", null, language);
        model.addAttribute("issued", issued);
        model.addAttribute("issuedFor", id);
        model.addAttribute("issuedShareText", text);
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
        return page(false, model);
    }

    @PostMapping("/handled")
    public String toggleHandled(@RequestParam("id") long id, RedirectAttributes redirect) {
        Optional<Boolean> handled = requests.toggleHandled(id);
        if (handled.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
        } else {
            redirect.addFlashAttribute("notice",
                    handled.get() ? "admin.requests.handledNotice" : "admin.requests.openNotice");
        }
        return REQUESTS;
    }

    @PostMapping("/delete")
    public String delete(@RequestParam("id") long id, RedirectAttributes redirect) {
        if (requests.delete(id)) {
            redirect.addFlashAttribute("notice", "admin.requests.deletedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.requests.notFound");
        }
        return REQUESTS;
    }

    private String page(boolean all, Model model) {
        model.addAttribute("rows", requests.list(all));
        model.addAttribute("all", all);
        model.addAttribute("dateTime", AdminDates.FORMAT);
        model.addAttribute("section", "requests");
        return "admin/requests";
    }
}
