package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Optional;

/**
 * The admin's account list: enable and disable accounts, issue password-reset links for normal users
 * and revoke pending ones. Only {@code ROLE_ADMIN} reaches {@code /admin/**} (everyone else gets 404,
 * see the security configuration); the routes do not exist in the demo profile.
 *
 * <p>A reset link is rendered in the response of the POST that creates it and nowhere else: it is
 * never put in a redirect, a flash attribute or a URL. Ids travel in the request body, not the path.
 */
@Controller
@Profile("!demo")
@RequestMapping("/admin")
public class AdminUserController {

    private static final String USERS = "redirect:/admin/users";

    private final AdminAccountService accounts;

    public AdminUserController(AdminAccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping
    public String root() {
        return USERS;
    }

    @GetMapping("/users")
    public String users(Model model) {
        return page(model);
    }

    @GetMapping("/activity")
    public String activity(@RequestParam(value = "q", required = false) String q, Model model) {
        model.addAttribute("activity", accounts.recentActivity(q));
        model.addAttribute("q", q == null ? "" : q.strip());
        model.addAttribute("dateTime", AdminDates.FORMAT);
        model.addAttribute("section", "activity");
        return "admin/activity";
    }

    @PostMapping("/users/disable")
    public String disable(@CurrentUserId long adminId, @RequestParam("id") long id, RedirectAttributes redirect) {
        return toggle(adminId, id, false, "admin.users.disabledNotice", redirect);
    }

    @PostMapping("/users/enable")
    public String enable(@CurrentUserId long adminId, @RequestParam("id") long id, RedirectAttributes redirect) {
        return toggle(adminId, id, true, "admin.users.enabledNotice", redirect);
    }

    private String toggle(long adminId, long id, boolean enabled, String noticeKey, RedirectAttributes redirect) {
        try {
            accounts.setEnabled(adminId, id, enabled);
            redirect.addFlashAttribute("notice", noticeKey);
        } catch (AdminRejectedException e) {
            redirect.addFlashAttribute("error", e.getMessageKey());
        }
        return USERS;
    }

    /** Creates the link and answers with the page that shows it; see the class comment. */
    @PostMapping("/users/reset")
    public String issueReset(@CurrentUserId long adminId, @RequestParam("id") long id, Model model,
                             RedirectAttributes redirect) {
        IssuedLink issued;
        try {
            issued = accounts.issuePasswordReset(adminId, id);
        } catch (AdminRejectedException e) {
            redirect.addFlashAttribute("error", e.getMessageKey());
            return USERS;
        }
        model.addAttribute("issued", issued);
        return page(model);
    }

    @PostMapping("/resets/revoke")
    public String revokeReset(@CurrentUserId long adminId, @RequestParam("id") long id, RedirectAttributes redirect) {
        if (accounts.revokePasswordReset(adminId, id)) {
            redirect.addFlashAttribute("notice", "admin.resets.revokedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.resets.notPending");
        }
        return USERS;
    }

    /**
     * Replaces a pending reset link by a new one for the same user; the new link is rendered in this
     * response only. A link that is no longer pending gets the same flash as a revoke.
     */
    @PostMapping("/resets/regenerate")
    public String regenerateReset(@CurrentUserId long adminId, @RequestParam("id") long id, Model model,
                                  RedirectAttributes redirect) {
        Optional<IssuedLink> issued;
        try {
            issued = accounts.regeneratePasswordReset(adminId, id);
        } catch (AdminRejectedException e) {
            redirect.addFlashAttribute("error", e.getMessageKey());
            return USERS;
        }
        if (issued.isEmpty()) {
            redirect.addFlashAttribute("error", "admin.resets.notPending");
            return USERS;
        }
        model.addAttribute("issued", issued.get());
        return page(model);
    }

    private String page(Model model) {
        model.addAttribute("accounts", accounts.listUsers());
        model.addAttribute("resets", accounts.pendingPasswordResets());
        model.addAttribute("dateTime", AdminDates.FORMAT);
        model.addAttribute("section", "users");
        return "admin/users";
    }
}
