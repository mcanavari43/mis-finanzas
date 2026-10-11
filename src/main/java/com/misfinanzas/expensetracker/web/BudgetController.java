package com.misfinanzas.expensetracker.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * The old Budgets page. Budgets are edited on the Customize page now ({@link CustomizeController}); this keeps
 * old links and bookmarks working.
 */
@Controller
@RequestMapping("/budgets")
public class BudgetController {

    @GetMapping
    public String list() {
        return "redirect:/customize";
    }
}
