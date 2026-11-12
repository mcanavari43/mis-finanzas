package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.IssuedLink;
import com.misfinanzas.expensetracker.admin.AdminAccountService.ResetView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.UserView;
import com.misfinanzas.expensetracker.admin.UserDirectory.Filter;
import com.misfinanzas.expensetracker.admin.UserDirectory.FilterCount;
import com.misfinanzas.expensetracker.admin.UserDirectory.Links;
import com.misfinanzas.expensetracker.admin.UserDirectory.Row;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The admin's Users screen: a filterable, searchable table of accounts and the detail panel of the selected one,
 * where the admin enables and disables the account, issues a password-reset link (normal users only) and revokes or
 * regenerates a pending one. Only {@code ROLE_ADMIN} reaches {@code /admin/**} (everyone else gets 404, see the
 * security configuration).
 *
 * <p>{@code GET /admin/users} takes {@code filter} (all | active | inactive | disabled, see
 * {@link UserDirectory.Filter}), {@code q} (an account id, or a fragment of the email) and {@code selected} (an
 * account id; anything that is not an existing account selects nothing). The actions post back the same
 * {@code filter} and {@code q} and land on the same account again.
 *
 * <p>A reset link is rendered in the response of the POST that creates it, inside that account's detail panel, and
 * nowhere else: it is never put in a redirect, a flash attribute or a URL. Ids travel in the request body, not the
 * path.
 */
@Controller
@RequestMapping("/admin")
public class AdminUserController {

    private final AdminAccountService accounts;
    private final Clock clock;

    public AdminUserController(AdminAccountService accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    @GetMapping("/users")
    public String users(@RequestParam(name = "filter", required = false) String filter,
                        @RequestParam(name = "q", required = false) String q,
                        @RequestParam(name = "selected", required = false) String selected, Model model) {
        return page(Filter.parse(filter), UserDirectory.normalize(q), parseId(selected), model);
    }

    @GetMapping("/activity")
    public String activity(@RequestParam(value = "q", required = false) String q, Model model) {
        model.addAttribute("activity", accounts.recentActivity(q));
        model.addAttribute("q", q == null ? "" : q.strip());
        model.addAttribute("section", "activity");
        return "admin/activity";
    }

    @PostMapping("/users/disable")
    public String disable(@CurrentUserId long adminId, @RequestParam("id") long id,
                          @RequestParam(name = "filter", required = false) String filter,
                          @RequestParam(name = "q", required = false) String q, RedirectAttributes redirect) {
        return toggle(adminId, id, false, "admin.users.disabledNotice", filter, q, redirect);
    }

    @PostMapping("/users/enable")
    public String enable(@CurrentUserId long adminId, @RequestParam("id") long id,
                         @RequestParam(name = "filter", required = false) String filter,
                         @RequestParam(name = "q", required = false) String q, RedirectAttributes redirect) {
        return toggle(adminId, id, true, "admin.users.enabledNotice", filter, q, redirect);
    }

    private String toggle(long adminId, long id, boolean enabled, String noticeKey, String filter, String q,
                          RedirectAttributes redirect) {
        try {
            accounts.setEnabled(adminId, id, enabled);
            redirect.addFlashAttribute("notice", noticeKey);
        } catch (AdminRejectedException e) {
            redirect.addFlashAttribute("error", e.getMessageKey());
        }
        return redirectTo(filter, q, id, redirect);
    }

    /** Creates the link and answers with the page that shows it in the account's detail; see the class comment. */
    @PostMapping("/users/reset")
    public String issueReset(@CurrentUserId long adminId, @RequestParam("id") long id,
                             @RequestParam(name = "filter", required = false) String filter,
                             @RequestParam(name = "q", required = false) String q, Model model,
                             RedirectAttributes redirect) {
        IssuedLink issued;
        try {
            issued = accounts.issuePasswordReset(adminId, id);
        } catch (AdminRejectedException e) {
            redirect.addFlashAttribute("error", e.getMessageKey());
            return redirectTo(filter, q, id, redirect);
        }
        return withIssued(issued, id, filter, q, model);
    }

    @PostMapping("/resets/revoke")
    public String revokeReset(@CurrentUserId long adminId, @RequestParam("id") long id,
                              @RequestParam(name = "filter", required = false) String filter,
                              @RequestParam(name = "q", required = false) String q, RedirectAttributes redirect) {
        Long owner = resetOwner(id);
        if (accounts.revokePasswordReset(adminId, id)) {
            redirect.addFlashAttribute("notice", "admin.resets.revokedNotice");
        } else {
            redirect.addFlashAttribute("error", "admin.resets.notPending");
        }
        return redirectTo(filter, q, owner, redirect);
    }

    /**
     * Replaces a pending reset link by a new one for the same user; the new link is rendered in this
     * response only. A link that is no longer pending gets the same flash as a revoke.
     */
    @PostMapping("/resets/regenerate")
    public String regenerateReset(@CurrentUserId long adminId, @RequestParam("id") long id,
                                  @RequestParam(name = "filter", required = false) String filter,
                                  @RequestParam(name = "q", required = false) String q, Model model,
                                  RedirectAttributes redirect) {
        Long owner = resetOwner(id);
        Optional<IssuedLink> issued;
        try {
            issued = accounts.regeneratePasswordReset(adminId, id);
        } catch (AdminRejectedException e) {
            redirect.addFlashAttribute("error", e.getMessageKey());
            return redirectTo(filter, q, owner, redirect);
        }
        if (issued.isEmpty() || owner == null) {
            redirect.addFlashAttribute("error", "admin.resets.notPending");
            return redirectTo(filter, q, owner, redirect);
        }
        return withIssued(issued.get(), owner, filter, q, model);
    }

    private String withIssued(IssuedLink issued, long userId, String filter, String q, Model model) {
        model.addAttribute("issued", issued);
        model.addAttribute("issuedFor", userId);
        return page(Filter.parse(filter), UserDirectory.normalize(q), userId, model);
    }

    /** The account a pending reset link belongs to; null when the link is unknown or no longer pending. */
    private Long resetOwner(long resetId) {
        return accounts.pendingPasswordResets().stream().filter(reset -> reset.id() == resetId)
                .map(ResetView::userId).findFirst().orElse(null);
    }

    private String page(Filter filter, String query, Long selectedId, Model model) {
        Instant now = clock.instant();
        Map<Long, ResetView> resets = new HashMap<>();
        accounts.pendingPasswordResets().forEach(reset -> resets.put(reset.userId(), reset));
        List<UserView> all = accounts.listUsers();
        List<UserView> matching = all.stream().filter(user -> UserDirectory.matches(user, query)).toList();

        // The counts follow the search, so each number is what its option lists.
        List<FilterCount> counts = Arrays.stream(Filter.values())
                .map(option -> new FilterCount(option,
                        matching.stream().filter(user -> option.matches(user, now)).count()))
                .toList();
        List<Row> rows = matching.stream().filter(user -> filter.matches(user, now))
                .map(user -> Row.of(user, resets.get(user.id()))).toList();
        // Any existing account may be selected, also one the filter or search leaves out (just disabled, say).
        Row selected = selectedId == null ? null : all.stream().filter(user -> user.id() == selectedId).findFirst()
                .map(user -> Row.of(user, resets.get(user.id()))).orElse(null);

        model.addAttribute("rows", rows);
        model.addAttribute("filterCounts", counts);
        model.addAttribute("filter", filter);
        model.addAttribute("q", query);
        model.addAttribute("links", new Links(filter, query));
        model.addAttribute("selectedUser", selected);
        model.addAttribute("history", selected == null ? List.of() : accounts.userHistory(selected.user().id()));
        model.addAttribute("section", "users");
        return "admin/users";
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

    /** Back to the list, keeping the filter, the search and the account the admin was looking at. */
    private static String redirectTo(String filter, String q, Long selectedId, RedirectAttributes redirect) {
        Filter parsed = Filter.parse(filter);
        String query = UserDirectory.normalize(q);
        if (parsed != Filter.ALL) {
            redirect.addAttribute("filter", parsed.param());
        }
        if (!query.isEmpty()) {
            redirect.addAttribute("q", query);
        }
        if (selectedId != null) {
            redirect.addAttribute("selected", selectedId);
        }
        return "redirect:/admin/users";
    }
}
