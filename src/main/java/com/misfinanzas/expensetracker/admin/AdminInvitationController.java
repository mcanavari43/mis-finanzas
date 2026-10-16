package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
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

import java.util.Optional;

/**
 * Creates, lists and revokes invitations. The invitation link is rendered in the response of the POST
 * that creates it and nowhere else: never in a redirect, a flash attribute or a URL, and never again
 * from the list (the database holds only a hash). Absent in the demo profile.
 */
@Controller
@Profile("!demo")
@RequestMapping("/admin/invitations")
public class AdminInvitationController {

    static final int MAX_LABEL_LENGTH = 100;

    private static final String INVITATIONS = "redirect:/admin/invitations";

    private final AdminAccountService accounts;

    public AdminInvitationController(AdminAccountService accounts) {
        this.accounts = accounts;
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

    private String page(Model model) {
        model.addAttribute("invitations", accounts.pendingInvitations());
        model.addAttribute("section", "invitations");
        return "admin/invitations";
    }
}
