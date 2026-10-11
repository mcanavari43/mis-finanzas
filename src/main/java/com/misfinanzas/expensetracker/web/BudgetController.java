package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.BudgetService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;

/**
 * The original budget endpoints: add one (or change the limit of an existing category/currency pair), edit a
 * limit, or remove a budget. Budgets are edited on the Customize page now ({@link CustomizeController}), so the
 * list page redirects there and every POST answers with a redirect to it; an invalid budget is flashed as an
 * error. Plain POST forms; CSRF tokens are rendered by th:action.
 */
@Controller
@RequestMapping("/budgets")
public class BudgetController {

    private static final Logger log = LoggerFactory.getLogger(BudgetController.class);
    private static final String PAGE = "redirect:/customize";

    private final BudgetService budgetService;

    public BudgetController(BudgetService budgetService) {
        this.budgetService = budgetService;
    }

    @GetMapping
    public String list() {
        return PAGE;
    }

    @PostMapping
    public String save(@CurrentUserId long userId, @Valid @ModelAttribute("form") BudgetForm form,
                       BindingResult bindingResult, RedirectAttributes redirect) {
        if (bindingResult.hasErrors()) {
            log.warn("Rejected budget due to validation errors: {}", bindingResult.getFieldErrors());
            redirect.addFlashAttribute("error", bindingResult.hasFieldErrors("currency")
                    ? "customize.currencyInvalid" : "budgets.limitInvalid");
            return PAGE;
        }
        budgetService.save(userId, form.getCategoryId(), form.getCurrency(), form.getMonthlyLimit());
        log.info("Budget saved: categoryId={} currency={}", form.getCategoryId(), form.getCurrency());
        return PAGE;
    }

    @PostMapping("/{id}")
    public String updateLimit(@CurrentUserId long userId, @PathVariable Long id,
                              @RequestParam(required = false) BigDecimal monthlyLimit, RedirectAttributes redirect) {
        if (!BudgetForm.isValidLimit(monthlyLimit)) {
            log.warn("Rejected budget limit update for id={}", id);
            redirect.addFlashAttribute("error", "budgets.limitInvalid");
            return PAGE;
        }
        budgetService.updateLimit(userId, id, monthlyLimit);
        log.info("Budget limit updated: id={}", id);
        return PAGE;
    }

    @PostMapping("/{id}/delete")
    public String delete(@CurrentUserId long userId, @PathVariable Long id) {
        budgetService.delete(userId, id);
        log.info("Budget deleted: id={}", id);
        return PAGE;
    }
}
