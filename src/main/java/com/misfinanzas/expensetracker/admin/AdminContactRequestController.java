package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.service.ContactRequestService;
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
 * The "Quiero usarla" requests sent from the public contact form: newest first, with every answer. The admin
 * marks a request as answered (and back) and deletes it once it is no longer needed. Like the rest of
 * {@code /admin/**}, only {@code ROLE_ADMIN} reaches it (everyone else gets 404); absent in the demo profile.
 */
@Controller
@Profile("!demo")
@RequestMapping("/admin/requests")
public class AdminContactRequestController {

    private static final String REQUESTS = "redirect:/admin/requests";

    private final ContactRequestService requests;

    public AdminContactRequestController(ContactRequestService requests) {
        this.requests = requests;
    }

    @GetMapping
    public String list(Model model) {
        model.addAttribute("requests", requests.list());
        model.addAttribute("dateTime", AdminDates.FORMAT);
        model.addAttribute("section", "requests");
        return "admin/requests";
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
}
