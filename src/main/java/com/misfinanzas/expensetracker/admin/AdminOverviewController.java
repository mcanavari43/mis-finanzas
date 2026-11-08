package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.web.ViewerDates;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.ZoneOffset;

/**
 * The admin home ({@code GET /admin}): the numbers that matter and what needs the admin's attention. Read-only;
 * the range is a plain link ({@code ?range=7|30|90}) so the page needs no script. Only {@code ROLE_ADMIN} reaches
 * {@code /admin/**} (everyone else gets 404, see the security configuration).
 */
@Controller
@RequestMapping("/admin")
public class AdminOverviewController {

    private final AdminOverviewService overview;

    public AdminOverviewController(AdminOverviewService overview) {
        this.overview = overview;
    }

    @GetMapping
    public String home(@RequestParam(value = "range", required = false) String range, Model model) {
        // The weeks of the chart follow the viewer's zone, the same one the page's dates are printed in.
        ViewerDates dates = (ViewerDates) model.getAttribute("dateTime");
        var zone = dates == null ? ZoneOffset.UTC : dates.zone();
        model.addAttribute("overview", overview.overview(AdminOverviewService.parseRange(range), zone));
        model.addAttribute("ranges", AdminOverviewService.RANGES);
        model.addAttribute("section", "home");
        return "admin/home";
    }
}
